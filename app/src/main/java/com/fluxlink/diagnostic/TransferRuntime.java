package com.fluxlink.diagnostic;

import android.app.*;
import android.content.*;
import android.net.*;
import android.net.wifi.*;
import android.os.*;
import java.io.*;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.InterfaceAddress;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

final class TransferRuntime {
 private static TransferRuntime instance;
 static synchronized TransferRuntime get(Context c){if(instance==null)instance=new TransferRuntime(c.getApplicationContext());return instance;}
 final Context context;
 final Handler main=new Handler(Looper.getMainLooper());
 final ExecutorService pool=Executors.newCachedThreadPool();
 final AtomicBoolean sending=new AtomicBoolean(),cancelled=new AtomicBoolean(),pairing=new AtomicBoolean();
 final FileTransfer files; final TrustedPeers trust;
 Nearby nearby;
 HotspotLink hotspot; final BleNearby ble;
 volatile boolean receiving;
 volatile int bandPreference; volatile boolean parallelEnabled;
 boolean dedicated,restoreWifi; volatile boolean keepReady,held; long idleSince; final Runnable heldTimeout=()->disconnectHeld(); final Runnable idleCheck=new Runnable(){public void run(){if(hotspot.reservation==null)return;if(files.incoming.get()>0){idleSince=android.os.SystemClock.elapsedRealtime();}else if(android.os.SystemClock.elapsedRealtime()-idleSince>=300000){finishHotspot();return;}main.postDelayed(this,15000);}};
 volatile String deviceName;
 private volatile WeakReference<MainActivity> screen=new WeakReference<>(null);
 String sendMessage="Nothing sending yet",receiveMessage="Waiting for a connection",btMessage="Bluetooth finds devices even without shared Wi-Fi.",btReceiveMessage="Bluetooth will arrange a private hotspot when a sender connects.";
 String selected="No receiver selected",ip="",key="";
 List<String> alternatives=Collections.emptyList();
 String lastSendProgress="",lastReceiveProgress="",wireResult=""; final ArrayDeque<Float> speedSamples=new ArrayDeque<>();
 private final ArrayDeque<String> log=new ArrayDeque<>();
 volatile TransferService service;
 TransferRuntime(Context c){
  context=c;trust=new TrustedPeers(c);deviceName=Nearby.clean(c.getSharedPreferences("flux_runtime",0).getString("name",Build.MODEL));
  files=new FileTransfer(c.getContentResolver(),this::say);files.parallel=new ParallelFiles(files,new File(c.getFilesDir(),"partial-v8"));files.direct=new DirectFiles(files,new File(c.getFilesDir(),"direct-v9"));files.direct64=new DirectFiles(files,new File(c.getFilesDir(),"direct-v10"),true);files.direct.concurrentVerify=c.getSharedPreferences("flux_runtime",0).getBoolean("concurrentVerify",false);files.direct64.concurrentVerify=files.direct.concurrentVerify;files.direct.largeRecords=c.getSharedPreferences("flux_runtime",0).getBoolean("largeRecords",true);files.direct.maxLanes=c.getSharedPreferences("flux_runtime",0).getInt("maxLanes",8);files.direct.bufferMode=c.getSharedPreferences("flux_runtime",0).getInt("bufferMode",0);files.receiveBuffer=c.getSharedPreferences("flux_runtime",0).getInt("receiveBuffer",2*1024*1024);bandPreference=c.getSharedPreferences("flux_runtime",0).getInt("band",0);parallelEnabled=c.getSharedPreferences("flux_runtime",0).getBoolean("parallel",false);
  keepReady=c.getSharedPreferences("flux_runtime",0).getBoolean("keepReady",false);dedicated=c.getSharedPreferences("flux_runtime",0).getBoolean("dedicated",true);restoreWifi=c.getSharedPreferences("flux_runtime",0).getBoolean("restoreWifi",false);files.endSession=()->main.postDelayed(()->{if(hotspot.reservation!=null&&files.incoming.get()==0)finishHotspot();},1200);
  nearby=new Nearby(deviceName,()->files.secret,this::approve,this::say,trust);
  hotspot=new HotspotLink(this);ble=new BleNearby(this);
 }
 MainActivity screen(){return screen.get();}
 void attach(MainActivity a){screen=new WeakReference<>(a);}
 void detach(MainActivity a){if(screen()==a)screen.clear();}
 void ui(java.util.function.Consumer<MainActivity> call){main.post(()->{MainActivity a=screen();if(a!=null&&!a.isDestroyed())call.accept(a);});}
 void say(String s){main.post(()->{
  if(log.size()>=200)log.removeFirst();log.addLast(s);
  if(s.startsWith("Sending ")||s.startsWith("Data sent ")||s.startsWith("Sent and verified ")||s.startsWith("Send failed")||s.startsWith("File queue"))sendMessage=s;
  if(s.startsWith("Data sent "))wireResult=s;
  if(s.startsWith("Sending ")){java.util.regex.Matcher m=java.util.regex.Pattern.compile("([0-9.]+) MB/s").matcher(s);if(m.find()){if(speedSamples.size()>=40)speedSamples.removeFirst();speedSamples.addLast(Float.parseFloat(m.group(1)));}}
  if(s.startsWith("Sending ")||s.startsWith("Data sent ")||s.startsWith("Sent and verified "))lastSendProgress=s;
  if(s.startsWith("Receiving ")||s.startsWith("Saved Downloads")||s.startsWith("File receive failed"))receiveMessage=s;
  if(s.startsWith("Receiving ")||s.startsWith("Saved Downloads")){lastReceiveProgress=s;idleSince=android.os.SystemClock.elapsedRealtime();}
  MainActivity a=screen();if(a!=null&&!a.isDestroyed())a.say(s);
  notifyState();
 });}
 void clearHistory(){log.clear();}
 String history(){return String.join("\n",log);}
 int approve(String name,String code)throws Exception{MainActivity a=screen();return a!=null&&!a.isDestroyed()?a.approve(name,code):0;}
 boolean busy(){return receiving||sending.get()||pairing.get()||held;}
 void startService(){context.startForegroundService(new Intent(context,TransferService.class));}
 void notifyState(){if(service!=null)service.refresh();ui(a->a.refreshHud());}
 void stopIfIdle(){if(!busy()&&service!=null)service.finishIfIdle();}
 void setName(String name){if(busy())return;deviceName=Nearby.clean(name);context.getSharedPreferences("flux_runtime",0).edit().putString("name",deviceName).apply();nearby.close();hotspot.close();nearby=new Nearby(deviceName,()->files.secret,this::approve,this::say,trust);hotspot=new HotspotLink(this);ip="";key="";selected="No receiver selected";}
 void startReceiver()throws Exception{
  if(receiving)return;receiving=true;
  try{startService();files.start();nearby.start();receiveMessage="Waiting for a sender";lastReceiveProgress="";notifyState();}
  catch(Exception e){receiving=false;nearby.stop();files.stopReceiving();stopIfIdle();throw e;}
 }
 void stopReceiver(){if(!receiving)return;main.removeCallbacks(idleCheck);receiving=false;ble.stopAdvertising();hotspot.stopReceiver();nearby.stop();files.stopReceiving();receiveMessage="Receiver stopped";btReceiveMessage="Bluetooth receiver stopped";ui(a->a.restoreRuntime());notifyState();stopIfIdle();offerRestore();}
 void cancel(){if(!sending.get())return;cancelled.set(true);files.cancelSending();say("Send failed: cancellation requested");}
 void startSend(List<Uri> uris,String dst,String source,byte[] secret,Network network,int streams)throws Exception{
  if(!sending.compareAndSet(false,true))throw new IllegalStateException("Transfer already running");
  held=false;main.removeCallbacks(heldTimeout);cancelled.set(false);try{startService();}catch(Exception e){sending.set(false);throw e;}
  List<Uri> list=new ArrayList<>(uris);List<String> candidates=new ArrayList<>(alternatives);lastSendProgress="";wireResult="";speedSamples.clear();sendMessage="Sending "+list.size()+" file(s)…";notifyState();
  pool.submit(()->{
   String chosen=dst,chosenSource=source;if(network==null&&candidates.size()>1){double best=0;for(String candidate:candidates){if(cancelled.get())break;String src=localSource(candidate);if(src.isEmpty())continue;try{double rate=files.parallel.probe(candidate,src,secret,null,cancelled,1);say(String.format(Locale.US,"Authenticated route %s: %.1f MB/s",candidate,rate));if(rate>best){best=rate;chosen=candidate;chosenSource=src;}}catch(Exception ignored){}}}final String destination=chosen,local=chosenSource;ExecutorService lanes=Executors.newFixedThreadPool(parallelEnabled?1:Math.max(1,Math.min(streams,4)));AtomicInteger ok=new AtomicInteger();
   try{List<Future<?>> jobs=new ArrayList<>();for(Uri u:list)jobs.add(lanes.submit(()->{if(cancelled.get())return;try{if(!parallelEnabled||!sendDirect(u,destination,local,secret,network,cancelled)&&!files.parallel.send(u,destination,local,secret,network,cancelled))files.send(u,destination,local,secret,network,cancelled);ok.incrementAndGet();}catch(Exception e){say("Send failed: "+e.getMessage());}}));for(Future<?> j:jobs)j.get();say("File queue: "+ok.get()+"/"+list.size()+" verified"+(cancelled.get()?" • cancelled":""));}
   catch(Exception e){say("Send failed: "+e.getMessage());}
   finally{lanes.shutdownNow();final boolean retain=keepReady&&network!=null&&!cancelled.get()&&ok.get()==list.size()&&network.equals(hotspot.network);if(network!=null&&!retain)try{files.finishSession(dst,secret,network);}catch(Exception e){say("Hotspot cleanup not acknowledged; receiver idle timeout will close it.");}for(Uri u:list)try{context.getContentResolver().releasePersistableUriPermission(u,Intent.FLAG_GRANT_READ_URI_PERMISSION);}catch(Exception ignored){}main.post(()->{sending.set(false);if(network!=null){if(retain&&keepReady&&network.equals(hotspot.network)&&ip.equals(dst)&&key.equals(FileTransfer.encode(secret))){held=true;selected="Same receiver • connection ready";main.removeCallbacks(heldTimeout);main.postDelayed(heldTimeout,180000);say("Private Wi-Fi connection retained for up to 3 minutes");}else{hotspot.releaseNetwork();ip="";key="";selected="Transfer finished • hotspot released";}ui(a->a.restoreRuntime());}notifyState();stopIfIdle();});}
  });
 }
 void setKeepReady(boolean on){keepReady=on;context.getSharedPreferences("flux_runtime",0).edit().putBoolean("keepReady",on).apply();if(!on&&held)disconnectHeld();}
 void linkReleased(){main.removeCallbacks(heldTimeout);if(held){held=false;lost();notifyState();stopIfIdle();}}
 void disconnectHeld(){
  if(!held||sending.get()||!pairing.compareAndSet(false,true))return;
  held=false;main.removeCallbacks(heldTimeout);
  final Network n=hotspot.network;final String dst=ip,code=key;final int generation=hotspot.joinGeneration;
  selected="Closing private connection…";notifyState();
  pool.submit(()->{try{if(n!=null)files.finishSession(dst,FileTransfer.decode(code),n);}catch(Exception e){say("Receiver will close its hotspot at idle timeout.");}
   finally{main.post(()->{if(hotspot.joinGeneration!=generation)return;hotspot.releaseNetwork();pairing.set(false);ip="";key="";selected="Connection closed";ui(a->{a.restoreRuntime();if(a.foreground&&a.page==1){a.automaticBle(false);a.scanNearby();a.scheduleDiscoveryRefresh();}});notifyState();stopIfIdle();});}});
 }
 boolean sendDirect(android.net.Uri u,String destination,String local,byte[] secret,android.net.Network network,java.util.concurrent.atomic.AtomicBoolean cancelled)throws Exception{DirectFiles d=files.direct64;d.maxLanes=files.direct.maxLanes;d.bufferMode=files.direct.bufferMode;d.largeRecords=files.direct.largeRecords;d.concurrentVerify=files.direct.concurrentVerify;return d.send(u,destination,local,secret,network,cancelled)||files.direct.send(u,destination,local,secret,network,cancelled);}
 void setLaneCap(int cap){files.direct.maxLanes=cap;context.getSharedPreferences("flux_runtime",0).edit().putInt("maxLanes",cap).apply();}
 void setBufferMode(int mode){files.direct.bufferMode=mode;context.getSharedPreferences("flux_runtime",0).edit().putInt("bufferMode",mode).apply();}
 void setReceiveBuffer(int mib){files.receiveBuffer=mib*1024*1024;context.getSharedPreferences("flux_runtime",0).edit().putInt("receiveBuffer",files.receiveBuffer).apply();}
 void setLargeRecords(boolean value){files.direct.largeRecords=value;context.getSharedPreferences("flux_runtime",0).edit().putBoolean("largeRecords",value).apply();}
 void setConcurrentVerify(boolean value){files.direct.concurrentVerify=value;files.direct64.concurrentVerify=value;context.getSharedPreferences("flux_runtime",0).edit().putBoolean("concurrentVerify",value).apply();}
 void setParallel(boolean value){parallelEnabled=value;context.getSharedPreferences("flux_runtime",0).edit().putBoolean("parallel",value).apply();}
 void setBand(int value){bandPreference=value;context.getSharedPreferences("flux_runtime",0).edit().putInt("band",value).apply();}
 void setDedicated(boolean value){dedicated=value;context.getSharedPreferences("flux_runtime",0).edit().putBoolean("dedicated",value).apply();}
 void markRestore(boolean value){restoreWifi=value;context.getSharedPreferences("flux_runtime",0).edit().putBoolean("restoreWifi",value).apply();}
 void hotspotStarted(){idleSince=android.os.SystemClock.elapsedRealtime();main.removeCallbacks(idleCheck);main.postDelayed(idleCheck,15000);}
 void finishHotspot(){if(hotspot.reservation==null)return;main.removeCallbacks(idleCheck);receiving=false;ble.stopAdvertising();hotspot.stopReceiver();nearby.stop();files.stopReceiving();btReceiveMessage="Private hotspot closed • transfer finished";ui(a->a.restoreRuntime());notifyState();stopIfIdle();offerRestore();}
 void offerRestore(){if(!restoreWifi)return;ui(a->a.offerWifiRestore());try{
  NotificationManager nm=context.getSystemService(NotificationManager.class);String channel="fluxlink_cleanup";nm.createNotificationChannel(new NotificationChannel(channel,"Connection restoration",NotificationManager.IMPORTANCE_DEFAULT));
  PendingIntent open=PendingIntent.getActivity(context,91,new Intent(android.provider.Settings.ACTION_WIFI_SETTINGS),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
  nm.notify(47636,new Notification.Builder(context,channel).setSmallIcon(android.R.drawable.stat_notify_sync).setContentTitle("FluxLink • restore Wi-Fi").setContentText("Turn Wi-Fi back on or reconnect to your previous router.").setContentIntent(open).setAutoCancel(true).build());
 }catch(Exception ignored){}}
 static String localSource(String dest){try{byte[] target=InetAddress.getByName(dest).getAddress();for(NetworkInterface ni:Collections.list(NetworkInterface.getNetworkInterfaces()))if(ni.isUp()&&Nearby.localInterface(ni))for(InterfaceAddress ia:ni.getInterfaceAddresses()){byte[] b=ia.getAddress().getAddress();int prefix=ia.getNetworkPrefixLength();if(b.length!=4||target.length!=4||prefix<1||prefix>32)continue;boolean match=true;for(int i=0;i<prefix;i++)if(((b[i/8]^target[i/8])&(1<<(7-i%8)))!=0){match=false;break;}if(match)return ia.getAddress().getHostAddress();}}catch(Exception ignored){}return "";}
 void paired(String dst,byte[] secret,String label){alternatives=Collections.singletonList(dst);pairedRoutes(dst,secret,label,alternatives);}
 void pairedRoutes(String dst,byte[] secret,String label,List<String> routes){alternatives=new ArrayList<>(new LinkedHashSet<>(routes));ip=dst;key=FileTransfer.encode(secret);selected=label;ui(a->{a.restoreRuntime();if(ip.equals(dst)&&key.equals(FileTransfer.encode(secret)))a.connectionReady();});}
 void lost(){ip="";key="";selected="Connection lost";ui(a->{a.recipientChosen=false;a.selectionReady=false;a.restoreRuntime();if(a.foreground&&a.page==1&&!sending.get()&&!pairing.get()){a.automaticBle(false);a.scanNearby();a.scheduleDiscoveryRefresh();}});}
 void destroyWork(){main.removeCallbacks(idleCheck);main.removeCallbacks(heldTimeout);held=false;receiving=false;ble.stopAdvertising();pairing.set(false);cancel();nearby.stop();hotspot.stopReceiver();hotspot.releaseNetwork();files.stopReceiving();receiveMessage="Receiver stopped";btReceiveMessage="Bluetooth receiver stopped";lost();notifyState();offerRestore();}
}
