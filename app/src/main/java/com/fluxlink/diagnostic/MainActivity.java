package com.fluxlink.diagnostic;
import android.app.*;
import android.os.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.net.wifi.*;
import android.net.wifi.p2p.*;
import android.view.*;
import android.widget.*;
import java.net.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public class MainActivity extends Activity {
 LinearLayout ui,peers; TextView log; EditText a,b,localA,localB;
 WifiP2pManager mgr; WifiP2pManager.Channel ch;
 boolean registered=false; volatile ServerSocket server;
 final int PORT=47631, MAGIC=0x464c3031;
 final ExecutorService pool=Executors.newCachedThreadPool();
 final AtomicBoolean running=new AtomicBoolean();
 final Set<Socket> active=Collections.newSetFromMap(new ConcurrentHashMap<Socket,Boolean>());
 void say(String s){runOnUiThread(()->{if(!isDestroyed())log.append(s+"\n");});}
 void button(String s,Runnable r){Button x=new Button(this);x.setText(s);ui.addView(x);x.setOnClickListener(v->r.run());}
 EditText field(String hint){EditText e=new EditText(this);e.setSingleLine(true);e.setHint(hint);ui.addView(e);return e;}
 String val(EditText e){return e.getText().toString().trim();}
 @Override public void onCreate(Bundle state){
  super.onCreate(state);getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
  ScrollView sc=new ScrollView(this);ui=new LinearLayout(this);ui.setOrientation(1);
  ui.setPadding(24,64,24,48);sc.addView(ui);setContentView(sc);
  TextView title=new TextView(this);title.setText("FluxLink • Diagnostics\nTrusted local networks only");title.setTextSize(22);ui.addView(title);
  log=new TextView(this);log.setTextIsSelectable(true);
  mgr=(WifiP2pManager)getSystemService(WIFI_P2P_SERVICE);if(mgr!=null)ch=mgr.initialize(this,getMainLooper(),null);
  button("Show network interfaces",this::info);
  button("Discover Wi-Fi Direct peers",()->{if(permit()&&mgr!=null)mgr.discoverPeers(ch,action("Discovery"));});
  button("Refresh peers / group info",()->{if(permit())refresh();});
  button("Create 5 GHz direct group",()->create(2));
  button("Create 6 GHz direct group (experimental)",()->create(3));
  button("Remove direct group",()->{if(permit()&&mgr!=null)mgr.removeGroup(ch,action("Remove group"));});
  peers=new LinearLayout(this);peers.setOrientation(1);ui.addView(peers);
  button("Start receiver (port 47631)",this::startServer);button("Stop receiver",this::stopServer);
  a=field("Destination A IPv4");localA=field("Source A IPv4 (optional)");
  b=field("Destination B IPv4 (dual test)");localB=field("Source B IPv4 (dual test)");
  for(int n:new int[]{1,2,4,8,16})button("Benchmark A • "+n+" stream(s) • 10 s",()->test(false,n));
  button("Benchmark A+B • 2 streams each",()->test(true,2));
  button("Clear log",()->log.setText(""));ui.addView(log);
  if(mgr!=null){IntentFilter f=new IntentFilter();f.addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION);f.addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION);if(Build.VERSION.SDK_INT>=33)registerReceiver(receiver,f,Context.RECEIVER_EXPORTED);else registerReceiver(receiver,f);registered=true;}
  permit();info();
 }
 boolean permit(){String p=Build.VERSION.SDK_INT>=33?"android.permission.NEARBY_WIFI_DEVICES":"android.permission.ACCESS_FINE_LOCATION";if(checkSelfPermission(p)!=PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{p},1);return false;}return true;}
 final BroadcastReceiver receiver=new BroadcastReceiver(){public void onReceive(Context c,Intent i){if(permit())refresh();}};
 WifiP2pManager.ActionListener action(String s){return new WifiP2pManager.ActionListener(){public void onSuccess(){say(s+": accepted");}public void onFailure(int reason){say(s+": failed (code "+reason+")");}};}
 void create(int band){if(!permit()||mgr==null)return;if(band==3&&Build.VERSION.SDK_INT<34){say("6 GHz band request unsupported");return;}try{
  WifiP2pConfig.Builder builder=new WifiP2pConfig.Builder().setNetworkName("DIRECT-FL-FluxLink").setPassphrase("FL"+UUID.randomUUID().toString().substring(0,12));
  if(band==3)builder.setGroupOperatingFrequency(5975);else builder.setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ);
  WifiP2pConfig cfg=builder.build();
  mgr.createGroup(ch,cfg,action("Create group"));
 }catch(Exception e){say(e.toString());}}
 void refresh(){if(mgr==null)return;try{
  mgr.requestPeers(ch,list->{peers.removeAllViews();for(WifiP2pDevice d:list.getDeviceList()){Button btn=new Button(this);btn.setText("Connect: "+d.deviceName);peers.addView(btn);btn.setOnClickListener(v->{WifiP2pConfig cfg=new WifiP2pConfig();cfg.deviceAddress=d.deviceAddress;mgr.connect(ch,cfg,action("Connect"));});}});
  mgr.requestConnectionInfo(ch,i->{if(i.groupFormed)say("Direct group owner IP: "+i.groupOwnerAddress+" | Owner: "+i.isGroupOwner);});
  mgr.requestGroupInfo(ch,g->{if(g!=null)say("Direct interface: "+g.getInterface()+" | frequency: "+g.getFrequency()+" MHz");});
 }catch(Exception e){say(e.toString());}}
 void info(){try{WifiManager w=(WifiManager)getApplicationContext().getSystemService(WIFI_SERVICE);WifiInfo i=w.getConnectionInfo();say("Wi-Fi: "+i.getFrequency()+" MHz, reported link "+i.getLinkSpeed()+" Mbps");if(Build.VERSION.SDK_INT>=31)say("STA+local-only STA support: "+w.isStaConcurrencyForLocalOnlyConnectionsSupported()+" (not proof of P2P concurrency)");for(NetworkInterface n:Collections.list(NetworkInterface.getNetworkInterfaces()))for(InetAddress ip:Collections.list(n.getInetAddresses()))if(n.isUp()&&!ip.isLoopbackAddress()&&ip instanceof Inet4Address)say(n.getName()+": "+ip.getHostAddress());}catch(Exception e){say(e.toString());}}
 void startServer(){if(server!=null)return;try{ServerSocket s=new ServerSocket();s.setReuseAddress(true);s.bind(new InetSocketAddress(PORT));server=s;say("Receiver started. Stop after testing.");pool.submit(()->{try{while(!s.isClosed()){Socket c=s.accept();if(active.size()>=40){c.close();continue;}active.add(c);pool.submit(()->receive(c));}}catch(Exception e){if(!s.isClosed())say(e.toString());}});}catch(Exception e){say(e.toString());}}
 void stopServer(){try{if(server!=null)server.close();}catch(Exception ignored){}server=null;for(Socket s:active)try{s.close();}catch(Exception ignored){}say("Receiver stopped");}
 void receive(Socket c){try(Socket sock=c){sock.setSoTimeout(20000);DataInputStream in=new DataInputStream(sock.getInputStream());if(in.readInt()!=MAGIC)return;byte[] buf=new byte[256*1024];long count=0;int n;while((n=in.read(buf))!=-1)count+=n;DataOutputStream out=new DataOutputStream(sock.getOutputStream());out.writeLong(count);out.flush();say(String.format(Locale.US,"Received %.1f MB via %s",count/1e6,sock.getLocalAddress().getHostAddress()));}catch(Exception e){say("Receiver: "+e.getMessage());}finally{active.remove(c);}}
 boolean ip(String x){if(!x.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}"))return false;for(String s:x.split("\\."))if(Integer.parseInt(s)>255)return false;return true;}
 void test(boolean dual,int streams){
  String da=val(a),db=val(b),sa=val(localA),sb=val(localB);
  if(!ip(da)||(!sa.isEmpty()&&!ip(sa))||(dual&&(!ip(db)||!ip(sa)||!ip(sb)||da.equals(db)||sa.equals(sb)))){say("Enter valid IPv4 addresses. Dual test needs distinct source and destination IPs.");return;}
  if(!running.compareAndSet(false,true))return;
  pool.submit(()->{try{
   int paths=dual?2:1;CountDownLatch ready=new CountDownLatch(paths*streams),go=new CountDownLatch(1);AtomicLong deadline=new AtomicLong();List<Future<Long>> jobs=new ArrayList<>();
   for(int p=0;p<paths;p++)for(int j=0;j<streams;j++){String d=p==0?da:db,s=p==0?sa:sb;jobs.add(pool.submit(()->send(d,s,ready,go,deadline)));}
   ready.await(8,TimeUnit.SECONDS);deadline.set(System.nanoTime()+10_000_000_000L);go.countDown();long[] counts=new long[paths];int failures=0;
   for(int i=0;i<jobs.size();i++)try{counts[i/streams]+=jobs.get(i).get(30,TimeUnit.SECONDS);}catch(Exception e){failures++;jobs.get(i).cancel(true);say("Stream failed: "+e.getMessage());}
   double total=0;for(int p=0;p<paths;p++){double rate=counts[p]/1e7;total+=rate;say(String.format(Locale.US,"Path %s: %.1f MB/s acknowledged",p==0?"A":"B",rate));}
   say(String.format(Locale.US,"Combined: %.1f MB/s nominal 10 s test; %d failed stream(s)",total,failures));
  }catch(Exception e){say(e.toString());}finally{running.set(false);}});
 }
 long send(String dst,String src,CountDownLatch ready,CountDownLatch go,AtomicLong deadline)throws Exception{
  boolean counted=false;
  try(Socket s=new Socket()){if(!src.isEmpty())s.bind(new InetSocketAddress(src,0));s.setSendBufferSize(1024*1024);s.connect(new InetSocketAddress(dst,PORT),5000);s.setSoTimeout(20000);DataOutputStream out=new DataOutputStream(s.getOutputStream());out.writeInt(MAGIC);byte[] buf=new byte[256*1024];new Random().nextBytes(buf);ready.countDown();counted=true;go.await();while(System.nanoTime()<deadline.get()&&!Thread.currentThread().isInterrupted())out.write(buf);s.shutdownOutput();return new DataInputStream(s.getInputStream()).readLong();}finally{if(!counted)ready.countDown();}
 }
 @Override protected void onDestroy(){stopServer();if(registered)unregisterReceiver(receiver);pool.shutdownNow();super.onDestroy();}
}
