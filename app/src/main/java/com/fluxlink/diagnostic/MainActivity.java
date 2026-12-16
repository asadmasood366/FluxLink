package com.fluxlink.diagnostic;
import android.app.*;
import android.os.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.net.wifi.*;
import android.net.*;
import android.graphics.Color;
import android.provider.Settings;
import android.net.wifi.p2p.*;
import android.view.*;
import android.widget.*;
import java.net.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public class MainActivity extends Activity {
 LinearLayout ui,peers; TextView log,pairDisplay; EditText a,b,localA,localB,pair; Spinner seconds; FileTransfer transfers; Updater updater; volatile int preferredStreams=4; final Handler handler=new Handler(Looper.getMainLooper());
 WifiP2pManager mgr; WifiP2pManager.Channel ch;
 boolean registered=false; volatile ServerSocket server;
 final int PORT=47631, MAGIC=0x464c3031;
 final ExecutorService pool=Executors.newCachedThreadPool();
 final AtomicBoolean running=new AtomicBoolean();
 final Set<Socket> active=Collections.newSetFromMap(new ConcurrentHashMap<Socket,Boolean>());
 void say(String s){runOnUiThread(()->{if(!isDestroyed())log.append(s+"\n");});}
 void button(String s,Runnable r){Button x=new Button(this);x.setText(s);x.setAllCaps(false);ui.addView(x);x.setOnClickListener(v->r.run());}
 void section(String s){TextView t=new TextView(this);t.setText(s);t.setTextSize(18);t.setTextColor(Color.rgb(85,220,180));t.setPadding(0,24,0,8);ui.addView(t);}
 EditText field(String hint){EditText e=new EditText(this);e.setSingleLine(true);e.setHint(hint);ui.addView(e);return e;}
 String val(EditText e){return e.getText().toString().trim();}
 @Override public void onCreate(Bundle state){
  super.onCreate(state);getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
  ScrollView sc=new ScrollView(this);ui=new LinearLayout(this);ui.setOrientation(1);
  ui.setPadding(24,64,24,48);sc.addView(ui);setContentView(sc);
  TextView title=new TextView(this);title.setText("FluxLink\nLocal file sharing + speed lab");title.setTextSize(22);ui.addView(title);
  log=new TextView(this);log.setTextIsSelectable(true);transfers=new FileTransfer(getContentResolver(),this::say);
  section("App updates");
  TextView updateStatus=new TextView(this);ui.addView(updateStatus);
  updater=new Updater(this,updateStatus,()->running.get()||server!=null||transfers.listener!=null);
  updateStatus.setText("Installed "+updater.current());
  CheckBox automatic=new CheckBox(this);automatic.setText("Automatically check for updates when opened");automatic.setChecked(updater.automatic());ui.addView(automatic);automatic.setOnCheckedChangeListener((v,on)->updater.automatic(on));
  button("Check for updates now",()->updater.check(true));
  button("Download available update",()->updater.download());
  button("Install downloaded update",()->updater.installDownloaded());
  section("File sharing");
  button("Start secure file receiver",()->{try{String code=transfers.start();pairDisplay.setText(code);say("File receiver ready on port 47632");info();}catch(Exception e){say(e.toString());}});
  pairDisplay=new TextView(this);pairDisplay.setText("Receiver pairing code appears here");pairDisplay.setTextIsSelectable(true);ui.addView(pairDisplay);
  button("Copy receiver pairing code",()->{if(transfers.secret!=null)((android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("FluxLink pairing",FileTransfer.encode(transfers.secret)));});
  button("Stop / cancel file transfers",()->{transfers.stop();pairDisplay.setText("Receiver stopped");});
  pair=field("Receiver pairing code (paste from other device)");
  button("Choose and send files to Destination A",this::pickFiles);
  button("Find receiver addresses / Wi-Fi gateway",this::suggestAddresses);
  button("Open system hotspot settings",()->{try{startActivity(new Intent("android.settings.TETHER_SETTINGS"));}catch(Exception e){startActivity(new Intent(Settings.ACTION_WIRELESS_SETTINGS));}});
  section("Connection setup");
  mgr=(WifiP2pManager)getSystemService(WIFI_P2P_SERVICE);if(mgr!=null)ch=mgr.initialize(this,getMainLooper(),null);
  button("Show network interfaces",this::info);
  button("Discover Wi-Fi Direct peers",()->{if(permit()&&mgr!=null)mgr.discoverPeers(ch,action("Discovery"));});
  button("Refresh peers / group info",()->{if(permit())refresh();});
  button("Create direct group • automatic channel",()->create(0));
  button("Create 5 GHz direct group",()->create(2));
  button("Create 6 GHz direct group • try channels",()->create(3));
  button("5 GHz channel options",()->chooseFrequency(false));
  button("6 GHz channel options (experimental)",()->chooseFrequency(true));
  button("Remove direct group",()->{if(permit()&&mgr!=null)mgr.removeGroup(ch,action("Remove group"));});
  peers=new LinearLayout(this);peers.setOrientation(1);ui.addView(peers);
  section("Network speed lab");
  button("Start benchmark receiver (port 47631)",this::startServer);button("Stop receiver",this::stopServer);
  a=field("Destination A IPv4");localA=field("Source A IPv4 (optional)");
  b=field("Destination B IPv4 (dual test)");localB=field("Source B IPv4 (dual test)");
  seconds=new Spinner(this);ArrayAdapter<String> durations=new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,new String[]{"10 seconds","30 seconds","60 seconds"});seconds.setAdapter(durations);ui.addView(seconds);
  button("Auto tune • compare 1, 2, 4, 8 streams",()->test(false,0));
  for(int n:new int[]{1,2,4,8,16})button("Benchmark A • "+n+" stream(s)",()->test(false,n));
  button("Benchmark A+B • 2 streams each",()->test(true,2));
  button("Clear log",()->log.setText(""));section("Results / progress");ui.addView(log);
  if(mgr!=null){IntentFilter f=new IntentFilter();f.addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION);f.addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION);if(Build.VERSION.SDK_INT>=33)registerReceiver(receiver,f,Context.RECEIVER_EXPORTED);else registerReceiver(receiver,f);registered=true;}
  permit();info();
 }
 boolean permit(){String p=Build.VERSION.SDK_INT>=33?"android.permission.NEARBY_WIFI_DEVICES":"android.permission.ACCESS_FINE_LOCATION";if(checkSelfPermission(p)!=PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{p},1);return false;}return true;}
 final BroadcastReceiver receiver=new BroadcastReceiver(){public void onReceive(Context c,Intent i){if(permit())refresh();}};
 WifiP2pManager.ActionListener action(String s){return new WifiP2pManager.ActionListener(){public void onSuccess(){say(s+": accepted");}public void onFailure(int reason){say(s+": failed (code "+reason+")");}};}
 void chooseFrequency(boolean six){
  int[] fs=six?new int[]{5975,6055,6135,6215,6295,6375}:new int[]{5180,5200,5220,5240,5745,5765,5785,5805};
  String[] labels=new String[fs.length];for(int i=0;i<fs.length;i++)labels[i]=fs[i]+" MHz";
  new AlertDialog.Builder(this).setTitle("Request permitted frequency").setItems(labels,(d,i)->createAttempt(new int[]{fs[i]},0,0)).show();
 }
 void create(int band){if(band==3){createAttempt(new int[]{5975,6055,6135,6215,6295,6375},0,0);}else createAttempt(new int[]{band==2?-2:-1},0,0);}
 void createAttempt(int[] candidates,int index,int retry){
  if(isDestroyed()||!permit()||mgr==null)return;
  if(index>=candidates.length){say("No requested channel accepted. Use hotspot or automatic direct mode.");return;}
  int freq=candidates[index];try{
   WifiP2pConfig.Builder builder=new WifiP2pConfig.Builder().setNetworkName("DIRECT-FL-FluxLink").setPassphrase("FL"+UUID.randomUUID().toString().substring(0,12));
   if(freq>0)builder.setGroupOperatingFrequency(freq);else if(freq==-2)builder.setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ);
   WifiP2pConfig cfg=builder.build();say("Requesting "+(freq>0?freq+" MHz":freq==-2?"5 GHz":"automatic channel"));
   mgr.createGroup(ch,cfg,new WifiP2pManager.ActionListener(){
    public void onSuccess(){say("Group creation accepted; refresh to confirm actual frequency");handler.postDelayed(()->{if(!isDestroyed())refresh();},1500);}
    public void onFailure(int reason){say("Group creation failed: "+reason);if(reason==WifiP2pManager.BUSY&&retry<1)handler.postDelayed(()->createAttempt(candidates,index,retry+1),2500);else if(reason!=WifiP2pManager.BUSY&&index+1<candidates.length)handler.postDelayed(()->createAttempt(candidates,index+1,0),1500);else say("No further retry; remove existing group or disable hotspot before retrying.");}
   });
  }catch(Exception e){say(e.toString());if(index+1<candidates.length)handler.postDelayed(()->createAttempt(candidates,index+1,0),1500);}
 }
 void suggestAddresses(){
  LinkedHashSet<String> options=new LinkedHashSet<>();
  try{ConnectivityManager cm=(ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);for(Network net:cm.getAllNetworks()){NetworkCapabilities caps=cm.getNetworkCapabilities(net);if(caps==null||!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))continue;LinkProperties lp=cm.getLinkProperties(net);if(lp==null)continue;for(RouteInfo route:lp.getRoutes())if(route.isDefaultRoute()&&route.getGateway() instanceof Inet4Address)options.add(route.getGateway().getHostAddress());}}catch(Exception e){say(e.toString());}
  if(mgr!=null&&permit())mgr.requestConnectionInfo(ch,i->{if(i.groupFormed&&!i.isGroupOwner&&i.groupOwnerAddress!=null)options.add(i.groupOwnerAddress.getHostAddress());showAddresses(options);});else showAddresses(options);
 }
 void showAddresses(Set<String> opts){if(opts.isEmpty()){say("No gateway or direct group owner found; enter peer IPv4 manually.");return;}String[] list=opts.toArray(new String[0]);new AlertDialog.Builder(this).setTitle("Possible receiver addresses (confirm on receiver)").setItems(list,(d,i)->{a.setText(list[i]);localA.setText(bestSource(list[i]));}).show();}
 String bestSource(String dest){try{byte[] target=InetAddress.getByName(dest).getAddress();int best=-1;String result="";for(NetworkInterface ni:Collections.list(NetworkInterface.getNetworkInterfaces())){if(!ni.isUp()||ni.isLoopback())continue;for(InterfaceAddress ia:ni.getInterfaceAddresses()){if(!(ia.getAddress() instanceof Inet4Address))continue;byte[] source=ia.getAddress().getAddress();int prefix=ia.getNetworkPrefixLength();if(prefix<1||prefix>32)continue;boolean match=true;for(int k=0;k<prefix;k++)if(((source[k/8]^target[k/8])&(1<<(7-k%8)))!=0){match=false;break;}if(match&&prefix>best){best=prefix;result=ia.getAddress().getHostAddress();}}}return result;}catch(Exception e){return "";}}
 void pickFiles(){
  if(!ip(val(a))){say("Enter receiver IP in Destination A first");return;}try{FileTransfer.decode(val(pair));}catch(Exception e){say("Enter receiver pairing code first");return;}
  Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.setType("*/*");i.addCategory(Intent.CATEGORY_OPENABLE);i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);startActivityForResult(i,77);
 }
 @Override protected void onActivityResult(int req,int result,Intent data){super.onActivityResult(req,result,data);if(req!=77||result!=RESULT_OK||data==null)return;
  List<Uri> files=new ArrayList<>();if(data.getClipData()!=null){for(int j=0;j<data.getClipData().getItemCount();j++)files.add(data.getClipData().getItemAt(j).getUri());}else if(data.getData()!=null)files.add(data.getData());
  String dst=val(a),src=val(localA);if(src.isEmpty())src=bestSource(dst);final String source=src;byte[] key;try{key=FileTransfer.decode(val(pair));}catch(Exception e){say("Invalid pairing code");return;}
  if(!running.compareAndSet(false,true)){say("Another transfer or benchmark is running");return;}
  pool.submit(()->{ExecutorService lanes=Executors.newFixedThreadPool(Math.max(1,Math.min(preferredStreams,4)));try{List<Future<?>> jobs=new ArrayList<>();for(Uri uri:files)jobs.add(lanes.submit(()->{try{transfers.send(uri,dst,source,key);}catch(Exception e){say("Send failed: "+e.getMessage());}}));for(Future<?> j:jobs)j.get();say("File queue finished; check verified results above.");}catch(Exception e){say(e.toString());}finally{lanes.shutdownNow();running.set(false);}});
 }
 void refresh(){if(mgr==null)return;try{
  mgr.requestPeers(ch,list->{peers.removeAllViews();for(WifiP2pDevice d:list.getDeviceList()){Button btn=new Button(this);btn.setText("Connect: "+d.deviceName);peers.addView(btn);btn.setOnClickListener(v->{WifiP2pConfig cfg=new WifiP2pConfig();cfg.deviceAddress=d.deviceAddress;mgr.connect(ch,cfg,action("Connect"));});}});
  mgr.requestConnectionInfo(ch,i->{if(i.groupFormed){say("Direct group owner IP: "+i.groupOwnerAddress+" | Owner: "+i.isGroupOwner);if(!i.isGroupOwner&&i.groupOwnerAddress!=null&&a!=null&&val(a).isEmpty()){String dst=i.groupOwnerAddress.getHostAddress();a.setText(dst);localA.setText(bestSource(dst));}}});
  mgr.requestGroupInfo(ch,g->{if(g!=null)say("Direct interface: "+g.getInterface()+" | frequency: "+g.getFrequency()+" MHz");});
 }catch(Exception e){say(e.toString());}}
 void info(){try{WifiManager w=(WifiManager)getApplicationContext().getSystemService(WIFI_SERVICE);WifiInfo i=w.getConnectionInfo();say("Wi-Fi client: "+i.getFrequency()+" MHz, reported link "+i.getLinkSpeed()+" Mbps (hotspot not reported here)");if(Build.VERSION.SDK_INT>=30)say("Wi-Fi standard code: "+i.getWifiStandard()+" (8 = Wi-Fi 7)");if(Build.VERSION.SDK_INT>=34)say("Associated MLO links: "+i.getAssociatedMloLinks());if(Build.VERSION.SDK_INT>=31)say("STA+local-only STA support: "+w.isStaConcurrencyForLocalOnlyConnectionsSupported()+" (not proof of P2P concurrency)");for(NetworkInterface n:Collections.list(NetworkInterface.getNetworkInterfaces()))for(InetAddress ip:Collections.list(n.getInetAddresses()))if(n.isUp()&&!ip.isLoopbackAddress()&&ip instanceof Inet4Address)say(n.getName()+": "+ip.getHostAddress());}catch(Exception e){say(e.toString());}}
 void startServer(){if(server!=null)return;try{ServerSocket s=new ServerSocket();s.setReuseAddress(true);s.bind(new InetSocketAddress(PORT));server=s;say("Receiver started. Stop after testing.");pool.submit(()->{try{while(!s.isClosed()){Socket c=s.accept();if(active.size()>=40){c.close();continue;}active.add(c);pool.submit(()->receive(c));}}catch(Exception e){if(!s.isClosed())say(e.toString());}});}catch(Exception e){say(e.toString());}}
 void stopServer(){try{if(server!=null)server.close();}catch(Exception ignored){}server=null;for(Socket s:active)try{s.close();}catch(Exception ignored){}say("Receiver stopped");}
 void receive(Socket c){try(Socket sock=c){sock.setSoTimeout(75000);DataInputStream in=new DataInputStream(sock.getInputStream());if(in.readInt()!=MAGIC)return;byte[] buf=new byte[256*1024];long count=0;int n;while((n=in.read(buf))!=-1)count+=n;DataOutputStream out=new DataOutputStream(sock.getOutputStream());out.writeLong(count);out.flush();say(String.format(Locale.US,"Received %.1f MB via %s",count/1e6,sock.getLocalAddress().getHostAddress()));}catch(Exception e){say("Receiver: "+e.getMessage());}finally{active.remove(c);}}
 boolean ip(String x){if(!x.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}"))return false;for(String s:x.split("\\."))if(Integer.parseInt(s)>255)return false;return true;}
 void test(boolean dual,int streams){
  String da=val(a),db=val(b),sa=val(localA),sb=val(localB);if(!ip(da)||(!sa.isEmpty()&&!ip(sa))||(dual&&(!ip(db)||(!sb.isEmpty()&&!ip(sb))||da.equals(db)))){say("Enter valid destination IPs; dual test needs distinct addresses");return;}
  final String srcA=sa.isEmpty()?bestSource(da):sa,srcB=dual&&sb.isEmpty()?bestSource(db):sb;
  if(dual&&(srcA.isEmpty()||srcB.isEmpty()||srcA.equals(srcB))){say("Dual test requires two distinct local source IPs");return;}
  int duration=seconds.getSelectedItemPosition()==0?10:seconds.getSelectedItemPosition()==1?30:60;
  if(!running.compareAndSet(false,true)){say("Already running");return;}
  pool.submit(()->{try{
   if(streams==0){double best=0;int winner=1;String winnerDest=da,winnerSrc=srcA;boolean second=ip(db)&&!da.equals(db);String sourceB=sb.isEmpty()&&second?bestSource(db):sb;for(int path=0;path<(second?2:1);path++){String dest=path==0?da:db,source=path==0?srcA:sourceB;for(int n:new int[]{1,2,4,8}){say("Auto tune "+dest+" / "+n+" streams");double rate=bench(dest,source,"","",false,n,duration);if(rate>best){best=rate;winner=n;winnerDest=dest;winnerSrc=source;}}}preferredStreams=winner;final String wd=winnerDest,ws=winnerSrc;if(best>0)runOnUiThread(()->{a.setText(wd);localA.setText(ws);});say(String.format(Locale.US,"Recommended: %s, %d streams, %.1f MB/s",winnerDest,winner,best));}
   else bench(da,srcA,db,srcB,dual,streams,duration);
  }catch(Exception e){say(e.toString());}finally{running.set(false);}});
 }
 double bench(String da,String sa,String db,String sb,boolean dual,int streams,int seconds)throws Exception{
   int paths=dual?2:1;CountDownLatch ready=new CountDownLatch(paths*streams),go=new CountDownLatch(1);AtomicLong deadline=new AtomicLong();List<Future<Long>> jobs=new ArrayList<>();
   for(int p=0;p<paths;p++)for(int j=0;j<streams;j++){String d=p==0?da:db,s=p==0?sa:sb;jobs.add(pool.submit(()->send(d,s,ready,go,deadline)));}
   ready.await(8,TimeUnit.SECONDS);long start=System.nanoTime();deadline.set(start+seconds*1_000_000_000L);go.countDown();long[] counts=new long[paths];int failures=0;
   for(int i=0;i<jobs.size();i++)try{counts[i/streams]+=jobs.get(i).get(seconds+25L,TimeUnit.SECONDS);}catch(Exception e){failures++;jobs.get(i).cancel(true);say("Stream failed: "+e.getMessage());}
   double elapsed=Math.max(seconds,(System.nanoTime()-start)/1e9),total=0;for(int p=0;p<paths;p++){double rate=counts[p]/1e6/elapsed;total+=rate;say(String.format(Locale.US,"Path %s: %.1f MB/s acknowledged",p==0?"A":"B",rate));}
   say(String.format(Locale.US,"Combined: %.1f MB/s over %.2f s; %d failed stream(s)",total,elapsed,failures));return failures==0?total:0;
 }
 long send(String dst,String src,CountDownLatch ready,CountDownLatch go,AtomicLong deadline)throws Exception{
  boolean counted=false;
  try(Socket s=new Socket()){if(!src.isEmpty())s.bind(new InetSocketAddress(src,0));s.setSendBufferSize(1024*1024);s.connect(new InetSocketAddress(dst,PORT),5000);s.setSoTimeout(75000);DataOutputStream out=new DataOutputStream(s.getOutputStream());out.writeInt(MAGIC);byte[] buf=new byte[256*1024];new Random().nextBytes(buf);ready.countDown();counted=true;go.await();while(System.nanoTime()<deadline.get()&&!Thread.currentThread().isInterrupted())out.write(buf);s.shutdownOutput();return new DataInputStream(s.getInputStream()).readLong();}finally{if(!counted)ready.countDown();}
 }
 @Override protected void onResume(){super.onResume();if(updater!=null)updater.autoCheck();}
 @Override protected void onDestroy(){handler.removeCallbacksAndMessages(null);if(transfers!=null)transfers.close();stopServer();if(registered)unregisterReceiver(receiver);pool.shutdownNow();super.onDestroy();}
}
