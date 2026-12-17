package com.fluxlink.diagnostic;

import android.bluetooth.*;
import android.content.*;
import android.net.*;
import android.net.wifi.*;
import android.os.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

final class HotspotLink {
 static final UUID SERVICE=UUID.fromString("a8cded60-6b2a-47aa-87cb-05ec0f314c05");
 static final int PAYLOAD=2048;
 final TransferRuntime a; final WifiManager wifi; final ConnectivityManager cm; final BluetoothAdapter bt;
 final ExecutorService worker=Executors.newCachedThreadPool();
 final ScheduledExecutorService timer=Executors.newSingleThreadScheduledExecutor();
 final Set<BluetoothSocket> sockets=Collections.newSetFromMap(new ConcurrentHashMap<BluetoothSocket,Boolean>());
 volatile BluetoothServerSocket server;
 volatile WifiManager.LocalOnlyHotspotReservation reservation;
 volatile Network network; volatile ConnectivityManager.NetworkCallback callback;
 volatile boolean closed;
 boolean starting;
 CompletableFuture<byte[]> preparing; int activeBand,requestedBand; boolean warming; volatile long connectStarted;
 int generation,attemptSerial;volatile int joinGeneration;
 HotspotLink(TransferRuntime a){this.a=a;wifi=(WifiManager)a.context.getSystemService(Context.WIFI_SERVICE);cm=(ConnectivityManager)a.context.getSystemService(Context.CONNECTIVITY_SERVICE);BluetoothManager manager=(BluetoothManager)a.context.getSystemService(Context.BLUETOOTH_SERVICE);bt=manager==null?null:manager.getAdapter();}
 void status(String text){a.main.post(()->{a.btMessage=text;a.ui(v->{v.btStatus.setText(text);v.refreshDiscoveryHud();});});}
 void receiverStatus(String text){a.main.post(()->{a.btReceiveMessage=text;a.ui(v->{v.btReceiveStatus.setText(text);v.refreshDiscoveryHud();});});}
 void listen()throws IOException{
  if(closed||server!=null)return;
  BluetoothServerSocket ss=bt.listenUsingRfcommWithServiceRecord("FluxLink",SERVICE);server=ss;
  worker.submit(()->{while(server==ss&&!closed)try{
   BluetoothSocket s=ss.accept();a.say("Bluetooth receiver: Classic socket accepted");sockets.add(s);ScheduledFuture<?> expiry=timer.schedule(()->closeSocket(s),180,TimeUnit.SECONDS);
   try{if(!a.receiving||a.files.secret==null)continue;Nearby.exchangeExtended(s.getInputStream(),packetOutput(s),false,a.deviceName,null,a::approve,PAYLOAD,0,this::safePayload,a.trust,x->a.say("Bluetooth receiver: "+x));receiverStatus(reservation!=null?"Hotspot ready • waiting for sender":"Hotspot unavailable");}
   catch(Exception e){if(server==ss)receiverStatus("Bluetooth handoff: "+Nearby.describe(e));a.say("Classic pairing failed: "+Nearby.describe(e));}
   finally{expiry.cancel(false);sockets.remove(s);closeSocket(s);}
  }catch(IOException e){if(server==ss){server=null;try{ss.close();}catch(IOException ignored){}receiverStatus("Bluetooth listener stopped: "+e.getMessage());}break;}});
 }
 static OutputStream packetOutput(BluetoothSocket socket)throws IOException{OutputStream out=socket.getOutputStream();int reported=socket.getMaxTransmitPacketSize();int limit=reported>0?Math.min(512,reported):256;return new OutputStream(){public void write(int v)throws IOException{out.write(v);}public void write(byte[] data,int off,int len)throws IOException{while(len>0){int n=Math.min(limit,len);out.write(data,off,n);off+=n;len-=n;}}public void flush()throws IOException{out.flush();}};}
 static void closeSocket(BluetoothSocket s){try{s.close();}catch(IOException ignored){}}
 byte[] safePayload(int peerCaps)throws Exception{
  try{byte[] result=payload(peerCaps);a.context.getSharedPreferences("flux_runtime",0).edit().putInt("lastHotspotPeerCaps",peerCaps).apply();return result;}catch(Exception e){
   String detail=Nearby.describe(e);if(detail.length()>400)detail=detail.substring(0,400);
   a.say("Receiver hotspot startup failed: "+detail);receiverStatus("Hotspot failed: "+detail);
   ByteArrayOutputStream bytes=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(bytes);
   // A blank SSID is never a valid connection. The error is inside the authenticated encrypted payload.
   out.writeUTF("");out.writeUTF(detail);out.writeInt(0);out.write(new byte[24]);out.writeUTF("");out.flush();
   return bytes.toByteArray();
  }
 }
 synchronized String rememberedSsid(int band){SharedPreferences prefs=a.context.getSharedPreferences("fluxlink_hotspot_identity",Context.MODE_PRIVATE);String k="ssid_"+band;String ssid=prefs.getString(k,null);if(ssid==null){ssid="FluxLink-"+UUID.randomUUID().toString().substring(0,12);prefs.edit().putString(k,ssid).apply();}return ssid;}
 synchronized void resetRememberedNetwork(){a.context.getSharedPreferences("fluxlink_hotspot_identity",Context.MODE_PRIVATE).edit().clear().apply();}
 int preferredBand(int peerCaps){
  int common=capabilities()&peerCaps;
  int requested=a.bandPreference==2?2:a.bandPreference==1?1:a.bandPreference==3?4:((common&4)!=0?4:(common&2)!=0?2:1);
  return (common&requested)!=0?requested:(common&2)!=0?2:1;
 }
 void prewarm(){
  if(closed||!a.receiving||!a.dedicated||reservation!=null||starting||warming||Build.VERSION.SDK_INT<36)return;
  int previous=a.context.getSharedPreferences("flux_runtime",0).getInt("lastHotspotPeerCaps",0);
  if(previous==0)return;
  warming=true;worker.submit(()->{try{payload(previous);a.say("Bluetooth receiver: hotspot prepared before device selection");}catch(Exception e){a.say("Bluetooth receiver: early hotspot not available; will retry when selected");}finally{a.main.post(()->warming=false);}});
 }
 byte[] payload(int peerCaps)throws Exception{
  CompletableFuture<byte[]> result=new CompletableFuture<>();
  a.main.post(()->prepare(peerCaps,result));
  try{return result.get(75,TimeUnit.SECONDS);}catch(TimeoutException e){a.main.post(()->{result.completeExceptionally(new IOException("Hotspot startup timed out"));});throw e;}
 }
 void prepare(int peerCaps,CompletableFuture<byte[]> result){
  if(result.isDone())return;
  if(closed||!a.receiving||a.files.secret==null){result.completeExceptionally(new IOException("Receiver stopped"));return;}
  int desired=preferredBand(peerCaps);
  if(starting&&preparing!=null){
   CompletableFuture<byte[]> wait=preparing;
   wait.whenComplete((data,error)->a.main.post(()->{if(error!=null){a.say("Bluetooth receiver: retrying hotspot after early preparation failure");}prepare(peerCaps,result);}));
   return;
  }
  if(reservation!=null){
   if(activeBand==0||((activeBand&peerCaps)!=0&&(activeBand==desired||requestedBand==desired))){a.say("Bluetooth receiver: reusing prepared hotspot");completePayload(result);return;}
   if(a.files.incoming.get()>0){result.completeExceptionally(new IOException("Current hotspot is busy"));return;}
   ++generation;WifiManager.LocalOnlyHotspotReservation old=reservation;reservation=null;activeBand=0;old.close();
  }
  starting=true;preparing=result;requestedBand=desired;int token=++generation;long begun=SystemClock.elapsedRealtime();receiverStatus("Starting private Wi-Fi hotspot…");
  int[] attempts=desired==4?new int[]{4,2,0}:desired==2?new int[]{2,0}:new int[]{1,0};
  a.main.postDelayed(()->{if(token==generation&&starting&&preparing==result){++generation;starting=false;preparing=null;result.completeExceptionally(new IOException("Android hotspot startup timed out"));}},60000);
  result.whenComplete((data,error)->a.say("Bluetooth receiver: hotspot preparation "+(SystemClock.elapsedRealtime()-begun)+" ms"+(error==null?"":" (failed)")));
  startBand(attempts,0,token,result);
 }
 static String hotspotError(int reason){switch(reason){case WifiManager.LocalOnlyHotspotCallback.ERROR_GENERIC:return "Generic Android hotspot failure";case WifiManager.LocalOnlyHotspotCallback.ERROR_NO_CHANNEL:return "No available Wi-Fi channel";case WifiManager.LocalOnlyHotspotCallback.ERROR_INCOMPATIBLE_MODE:return "Conflicting Wi-Fi or mobile hotspot mode; turn off an existing manual hotspot first";case WifiManager.LocalOnlyHotspotCallback.ERROR_TETHERING_DISALLOWED:return "Hotspot disallowed by Android";default:return "Android error "+reason;}}
 int capabilities(){int mask=1;try{if(wifi.is5GHzBandSupported())mask|=2;if(Build.VERSION.SDK_INT>=30&&wifi.is6GHzBandSupported()&&!Build.MODEL.equalsIgnoreCase("TB323FU"))mask|=4;}catch(Exception ignored){}return mask;}
 void startBand(int[] bands,int index,int token,CompletableFuture<byte[]> result){
  if(closed||token!=generation||!a.receiving||!starting||result.isDone())return;
  final int attempt=++attemptSerial;
  int band=bands[index];if(Build.VERSION.SDK_INT<36)band=0;
  final int requested=band;
  String requestLabel=band==4?"6 GHz":band==2?"5 GHz":band==1?"2.4 GHz":"system-selected";receiverStatus("Requesting "+requestLabel+" hotspot…");a.say("Bluetooth receiver: requesting "+requestLabel+" hotspot");
  WifiManager.LocalOnlyHotspotCallback cb=new WifiManager.LocalOnlyHotspotCallback(){
   @Override public void onStarted(WifiManager.LocalOnlyHotspotReservation r){if(closed||token!=generation||attempt!=attemptSerial||!a.receiving||!starting||result.isDone()){r.close();return;}starting=false;preparing=null;reservation=r;activeBand=requested;a.say("Bluetooth receiver: Android hotspot started");a.hotspotStarted();completePayload(result);a.ui(v->v.updateReceive());}
   @Override public void onFailed(int reason){if(token!=generation||attempt!=attemptSerial)return;if(!starting||result.isDone()){a.say("Bluetooth receiver: late hotspot failure callback ("+reason+"); no automatic band switch");return;}++attemptSerial;a.say("Bluetooth receiver: hotspot rejected: "+hotspotError(reason));if(requested!=0&&index+1<bands.length){a.main.postDelayed(()->startBand(bands,index+1,token,result),600);return;}starting=false;preparing=null;receiverStatus("Hotspot unavailable ("+reason+"). Try existing Wi-Fi.");result.completeExceptionally(new IOException("Hotspot unavailable: "+hotspotError(reason)));}
   @Override public void onStopped(){if(token!=generation||attempt!=attemptSerial)return;++attemptSerial;a.say("Bluetooth receiver: Android reports hotspot stopped");starting=false;preparing=null;activeBand=0;reservation=null;receiverStatus("Private hotspot stopped");result.completeExceptionally(new IOException("Hotspot stopped"));}
  };
  try{
   if(band==0){a.say("Bluetooth receiver: using Android-managed hotspot; repeat Wi-Fi approval may be required");wifi.startLocalOnlyHotspot(cb,new Handler(Looper.getMainLooper()));return;}
   String ssid=rememberedSsid(band),pass=UUID.randomUUID().toString().replace("-","");
   Class<?> type=Class.forName("android.net.wifi.SoftApConfiguration$Builder");Object builder=type.getConstructor().newInstance();
   // Android 16 public builder methods. Older hidden setters are not reliable on retail devices.
   type.getMethod("setWifiSsid",WifiSsid.class).invoke(builder,WifiSsid.fromBytes(ssid.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
   type.getMethod("setPassphrase",String.class,int.class).invoke(builder,pass,band==4?SoftApConfiguration.SECURITY_TYPE_WPA3_SAE:SoftApConfiguration.SECURITY_TYPE_WPA2_PSK);
   android.util.SparseIntArray channels=new android.util.SparseIntArray();channels.put(band,0);
   type.getMethod("setChannels",android.util.SparseIntArray.class).invoke(builder,channels);SoftApConfiguration config=(SoftApConfiguration)type.getMethod("build").invoke(builder);
   WifiManager.class.getMethod("startLocalOnlyHotspotWithConfiguration",SoftApConfiguration.class,java.util.concurrent.Executor.class,WifiManager.LocalOnlyHotspotCallback.class).invoke(wifi,config,a.context.getMainExecutor(),cb);
  }catch(Exception e){if(token!=generation||attempt!=attemptSerial||!starting||result.isDone())return;++attemptSerial;a.say("Bluetooth receiver: configured hotspot request failed: "+e.getClass().getSimpleName()+(e.getCause()==null?"":" / "+e.getCause().getClass().getSimpleName()));if(requested!=0&&index+1<bands.length){a.main.postDelayed(()->startBand(bands,index+1,token,result),600);return;}starting=false;preparing=null;result.completeExceptionally(e);}
 }
 void completePayload(CompletableFuture<byte[]> f){
  try{
   String ssid,pass;int security=2;
   if(Build.VERSION.SDK_INT>=30){SoftApConfiguration config=reservation.getSoftApConfiguration();ssid=config.getSsid();pass=config.getPassphrase();int type=config.getSecurityType();if(type==SoftApConfiguration.SECURITY_TYPE_WPA3_SAE)security=3;else if(type!=SoftApConfiguration.SECURITY_TYPE_WPA2_PSK&&type!=SoftApConfiguration.SECURITY_TYPE_WPA3_SAE_TRANSITION)throw new IOException("Unsupported hotspot security");}
   else{WifiConfiguration config=reservation.getWifiConfiguration();ssid=config.SSID;pass=config.preSharedKey;}
   if(ssid==null||ssid.isEmpty()||pass==null||a.files.secret==null)throw new IOException("Hotspot credentials unavailable");
   ssid=unquote(ssid);pass=unquote(pass);a.say(ssid.startsWith("FluxLink-")?"Bluetooth receiver: remembered hotspot name in use":"Bluetooth receiver: system-managed hotspot name in use; Wi-Fi approval may repeat");
   ByteArrayOutputStream bytes=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(bytes);
   out.writeUTF(ssid);out.writeUTF(pass);out.writeInt(security);out.write(a.files.secret);out.writeUTF(String.join(",",Nearby.addresses()));out.flush();
   if(bytes.size()>PAYLOAD)throw new IOException("Hotspot details too long");a.say("Bluetooth receiver: hotspot connection details prepared");f.complete(bytes.toByteArray());
  }catch(Exception e){f.completeExceptionally(e);}
 }
 static String unquote(String s){return s.length()>1&&s.startsWith("\"")&&s.endsWith("\"")?s.substring(1,s.length()-1):s;}
 void acceptBle(BluetoothSocket socket){a.say("Bluetooth receiver: LE socket accepted");sockets.add(socket);worker.submit(()->{ScheduledFuture<?> expiry=timer.schedule(()->closeSocket(socket),180,TimeUnit.SECONDS);try{if(!a.receiving||a.files.secret==null)return;Nearby.exchangeExtended(socket.getInputStream(),packetOutput(socket),false,a.deviceName,null,a::approve,PAYLOAD,0,this::safePayload,a.trust,x->a.say("Bluetooth receiver: "+x));receiverStatus(reservation!=null?"Private Wi-Fi link ready":"Hotspot unavailable");}catch(Exception e){receiverStatus("Nearby pairing: "+Nearby.describe(e));a.say("BLE pairing failed: "+Nearby.describe(e));}finally{expiry.cancel(false);sockets.remove(socket);closeSocket(socket);}});}
 void connect(BluetoothDevice device){connect(device,0);}
 BluetoothSocket openBluetooth(BluetoothDevice device,int psm)throws IOException{
  BluetoothSocket socket=psm>0?device.createInsecureL2capChannel(psm):device.createRfcommSocketToServiceRecord(SERVICE);
  sockets.add(socket);ScheduledFuture<?> expiry=timer.schedule(()->closeSocket(socket),15,TimeUnit.SECONDS);
  boolean ok=false;
  try{socket.connect();ok=true;return socket;}finally{expiry.cancel(false);if(!ok){sockets.remove(socket);closeSocket(socket);}}
 }
 void connect(BluetoothDevice device,int psm){
  if(closed||a.sending.get()||!a.pairing.compareAndSet(false,true)){status("Another operation is active");return;}
  connectStarted=SystemClock.elapsedRealtime();releaseNetwork();a.ip="";a.key="";a.selected="Connecting to receiver…";a.ui(v->{v.sendIp.setText("");v.sendKey.setText("");v.selectedStatus.setText(a.selected);v.refreshDiscoveryHud();});
  status(psm>0?"Opening Bluetooth LE channel…":"Opening Classic Bluetooth channel…");
  worker.submit(()->{String stage="Bluetooth socket";try{
   bt.cancelDiscovery();BluetoothSocket opened;
   try{opened=openBluetooth(device,psm);}catch(IOException first){
    if(psm<=0)throw first;
    a.say("BLE channel open failed: "+Nearby.describe(first));
    status("BLE connection unavailable • trying Classic Bluetooth…");
    try{opened=openBluetooth(device,0);}catch(Exception second){throw new IOException("BLE: "+Nearby.describe(first)+"; Classic: "+Nearby.describe(second),second);}
   }
   final BluetoothSocket s=opened;
   ScheduledFuture<?> expiry=timer.schedule(()->closeSocket(s),180,TimeUnit.SECONDS);
   byte[] data;
   try{stage="Secure pairing";a.say("Bluetooth sender: socket ready after "+(SystemClock.elapsedRealtime()-connectStarted)+" ms");status("Bluetooth connected • authenticating device…");data=Nearby.exchangeExtended(s.getInputStream(),packetOutput(s),true,a.deviceName,null,a::approve,PAYLOAD,capabilities(),null,a.trust,x->a.say("Bluetooth sender: "+x));}
   finally{expiry.cancel(false);sockets.remove(s);closeSocket(s);}
   stage="Hotspot details";
   DataInputStream in=new DataInputStream(new ByteArrayInputStream(data));String ssid=in.readUTF(),pass=in.readUTF();int security=in.readInt();byte[] key=new byte[24];in.readFully(key);String ips=in.readUTF();if(ssid.isEmpty())throw new IOException("Receiver hotspot: "+pass);
   a.say("Bluetooth sender: credentials ready after "+(SystemClock.elapsedRealtime()-connectStarted)+" ms");a.main.post(()->join(ssid,pass,security,key,ips));
  }catch(Exception e){final String error=stage+": "+Nearby.describe(e);a.say("Bluetooth handoff failed: "+error);a.main.post(()->{a.pairing.set(false);a.selected="Connection failed • tap device to retry";status(error);a.ui(v->{v.selectedStatus.setText(a.selected);v.refreshDiscoveryHud();if(v.foreground&&v.page==1){v.automaticBle(false);v.scanNearby();}});});}});
 }
 void join(String ssid,String pass,int security,byte[] key,String ips){
  if(closed){a.pairing.set(false);return;}
  status("Connecting to receiver Wi-Fi… Android may request approval.");
  int token=++joinGeneration;
  try{
   WifiNetworkSpecifier.Builder spec=new WifiNetworkSpecifier.Builder().setSsid(ssid);
   if(security==3)spec.setWpa3Passphrase(pass);else spec.setWpa2Passphrase(pass);
   NetworkRequest req=new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).setNetworkSpecifier(spec.build()).build();
   callback=new ConnectivityManager.NetworkCallback(){
    boolean probing;volatile boolean ready;volatile LinkProperties latest;
    @Override public void onAvailable(Network n){if(!closed&&token==joinGeneration){network=n;a.say("Bluetooth sender: Wi-Fi available after "+(SystemClock.elapsedRealtime()-connectStarted)+" ms");}}
    @Override public void onLinkPropertiesChanged(Network n,LinkProperties lp){
     if(ready||closed||token!=joinGeneration)return;
     latest=lp;if(probing)return;boolean ipv4=false;for(LinkAddress la:lp.getLinkAddresses())if(la.getAddress() instanceof Inet4Address)ipv4=true;
     if(!ipv4)return;probing=true;network=n;
     worker.submit(()->{String found=null;long until=SystemClock.elapsedRealtime()+14000;
      while(found==null&&SystemClock.elapsedRealtime()<until){
       if(closed||token!=joinGeneration)return;
       LinkProperties current=latest;List<String> candidates=hotspotCandidates(current,ips);
       if(!candidates.isEmpty()){a.say("Bluetooth sender: checking "+current.getInterfaceName()+" routes "+candidates);found=fastReachability(n,candidates,key,token);}
       if(found==null)try{Thread.sleep(500);}catch(InterruptedException e){Thread.currentThread().interrupt();return;}
      }
      String dest=found;a.main.post(()->{if(closed||token!=joinGeneration)return;if(dest==null){failJoin("Wi-Fi joined but authenticated receiver not reachable.");return;}ready=true;a.pairing.set(false);a.say("Bluetooth sender: connection ready after "+(SystemClock.elapsedRealtime()-connectStarted)+" ms");a.paired(dest,key,"Connected via private Wi-Fi hotspot ✓");status("Bluetooth handoff complete • Wi-Fi transfers ready");});
     });
    }
    @Override public void onUnavailable(){a.main.post(()->{if(token==joinGeneration){failJoin("Wi-Fi connection declined or unavailable.");}});}
    @Override public void onLost(Network n){a.main.post(()->{if(token==joinGeneration){releaseNetwork();a.pairing.set(false);status("Hotspot connection lost. Select receiver again.");a.say("Bluetooth sender: Wi-Fi network lost");a.lost();a.notifyState();a.stopIfIdle();}});}
   };
   cm.requestNetwork(req,callback,45000);
   a.main.postDelayed(()->{if(token==joinGeneration&&a.pairing.get()){failJoin("Hotspot connection timed out. Retry.");}},60000);
  }catch(Exception e){failJoin("Could not join hotspot: "+Nearby.describe(e));}
 }
 List<String> hotspotCandidates(LinkProperties lp,String ips){
  LinkedHashSet<String> candidates=new LinkedHashSet<>();
  if(lp==null)return new ArrayList<>();
  if(Build.VERSION.SDK_INT>=30&&lp.getDhcpServerAddress()!=null)candidates.add(lp.getDhcpServerAddress().getHostAddress());
  for(RouteInfo route:lp.getRoutes())if(route.hasGateway()&&route.getGateway() instanceof Inet4Address)candidates.add(route.getGateway().getHostAddress());
  for(String ip:ips.split(","))if(validIp(ip))for(LinkAddress la:lp.getLinkAddresses())if(la.getAddress() instanceof Inet4Address&&sameSubnet(la,ip)&&!la.getAddress().getHostAddress().equals(ip)){candidates.add(ip);break;}
  for(LinkAddress la:lp.getLinkAddresses())candidates.remove(la.getAddress().getHostAddress());
  return new ArrayList<>(candidates);
 }
 boolean checkAddress(Network n,String ip,byte[] key,int token){
  try(Socket socket=n.getSocketFactory().createSocket()){
   if(closed||token!=joinGeneration)return false;
   ScheduledFuture<?> deadline=timer.schedule(()->{try{socket.close();}catch(IOException ignored){}},2400,TimeUnit.MILLISECONDS);
   try{socket.connect(new InetSocketAddress(ip,FileTransfer.PORT),1500);FileTransfer.Session session=new FileTransfer.Session(socket,key,true);socket.setSoTimeout(1500);byte[] header=FileTransfer.header(DirectFiles.CMD,-4);session.write(header,header.length);session.flush();a.files.direct.command(session,0,"","",0);DirectFiles.requireAck(session);return true;}finally{deadline.cancel(false);}
  }catch(Exception e){return false;}
 }
 String fastReachability(Network n,List<String> candidates,byte[] key,int token){
  ArrayList<String> unique=new ArrayList<>(new LinkedHashSet<>(candidates));if(unique.size()>4)unique=new ArrayList<>(unique.subList(0,4));
  CompletionService<String> results=new ExecutorCompletionService<>(worker);List<Future<String>> tasks=new ArrayList<>();
  for(String ip:unique)tasks.add(results.submit(()->checkAddress(n,ip,key,token)?ip:null));
  long end=SystemClock.elapsedRealtime()+2600;try{for(int i=0;i<tasks.size();i++){long left=end-SystemClock.elapsedRealtime();if(left<=0)break;Future<String> done=results.poll(left,TimeUnit.MILLISECONDS);if(done==null)break;String ip=done.get();if(ip!=null)return ip;}}catch(InterruptedException e){Thread.currentThread().interrupt();}catch(Exception ignored){}finally{for(Future<String> t:tasks)t.cancel(true);}return null;
 }
 void failJoin(String message){a.pairing.set(false);releaseNetwork();a.selected="Connection failed • tap device to retry";status(message);a.say(message);a.ui(v->{v.selectedStatus.setText(a.selected);v.refreshDiscoveryHud();if(v.foreground&&v.page==1){v.automaticBle(false);v.scanNearby();}});}
 static boolean validIp(String ip){try{return ip.matches("[0-9.]+")&&InetAddress.getByName(ip) instanceof Inet4Address&&ip.split("\\.").length==4;}catch(Exception e){return false;}}
 static boolean sameSubnet(LinkAddress a,String ip){try{byte[] x=a.getAddress().getAddress(),y=InetAddress.getByName(ip).getAddress();if(x.length!=4||y.length!=4)return false;for(int i=0;i<a.getPrefixLength();i++)if(((x[i/8]^y[i/8])&(1<<(7-i%8)))!=0)return false;return true;}catch(Exception e){return false;}}
 void releaseNetwork(){a.linkReleased();++joinGeneration;ConnectivityManager.NetworkCallback c=callback;callback=null;network=null;if(c!=null)try{cm.unregisterNetworkCallback(c);}catch(Exception ignored){}}
 void stopReceiver(){++generation;starting=false;activeBand=0;CompletableFuture<byte[]> waiting=preparing;preparing=null;if(waiting!=null)waiting.completeExceptionally(new IOException("Receiver stopped"));BluetoothServerSocket s=server;server=null;if(s!=null)try{s.close();}catch(IOException ignored){}for(BluetoothSocket x:sockets)closeSocket(x);WifiManager.LocalOnlyHotspotReservation r=reservation;reservation=null;if(r!=null)r.close();}
 void close(){closed=true;stopReceiver();releaseNetwork();worker.shutdownNow();timer.shutdownNow();}
}
