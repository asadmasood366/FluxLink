package com.fluxlink.diagnostic;

import android.app.*;
import android.content.*;
import android.net.*;
import android.net.wifi.*;
import android.os.*;
import java.io.*;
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
 final FileTransfer files;
 Nearby nearby;
 HotspotLink hotspot;
 volatile boolean receiving;
 volatile String deviceName;
 private volatile WeakReference<MainActivity> screen=new WeakReference<>(null);
 String sendMessage="Nothing sending yet",receiveMessage="Waiting for a connection",btMessage="Bluetooth finds devices even without shared Wi-Fi.",btReceiveMessage="Bluetooth will arrange a private hotspot when a sender connects.";
 String selected="No receiver selected",ip="",key="";
 String lastSendProgress="",lastReceiveProgress="";
 private final ArrayDeque<String> log=new ArrayDeque<>();
 volatile TransferService service;
 TransferRuntime(Context c){
  context=c;deviceName=Nearby.clean(c.getSharedPreferences("flux_runtime",0).getString("name",Build.MODEL));
  files=new FileTransfer(c.getContentResolver(),this::say);
  nearby=new Nearby(deviceName,()->files.secret,this::approve,this::say);
  hotspot=new HotspotLink(this);
 }
 MainActivity screen(){return screen.get();}
 void attach(MainActivity a){screen=new WeakReference<>(a);}
 void detach(MainActivity a){if(screen()==a)screen.clear();}
 void ui(java.util.function.Consumer<MainActivity> call){main.post(()->{MainActivity a=screen();if(a!=null&&!a.isDestroyed())call.accept(a);});}
 void say(String s){main.post(()->{
  if(log.size()>=200)log.removeFirst();log.addLast(s);
  if(s.startsWith("Sending ")||s.startsWith("Sent and verified ")||s.startsWith("Send failed")||s.startsWith("File queue"))sendMessage=s;
  if(s.startsWith("Sending ")||s.startsWith("Sent and verified "))lastSendProgress=s;
  if(s.startsWith("Receiving ")||s.startsWith("Saved Downloads")||s.startsWith("File receive failed"))receiveMessage=s;
  if(s.startsWith("Receiving ")||s.startsWith("Saved Downloads"))lastReceiveProgress=s;
  MainActivity a=screen();if(a!=null&&!a.isDestroyed())a.say(s);
  notifyState();
 });}
 String history(){return String.join("\n",log);}
 boolean approve(String name,String code)throws Exception{MainActivity a=screen();return a!=null&&!a.isDestroyed()&&a.approve(name,code);}
 boolean busy(){return receiving||sending.get()||pairing.get();}
 void startService(){context.startForegroundService(new Intent(context,TransferService.class));}
 void notifyState(){if(service!=null)service.refresh();ui(a->a.refreshHud());}
 void stopIfIdle(){if(!busy()&&service!=null)service.finishIfIdle();}
 void setName(String name){if(busy())return;deviceName=Nearby.clean(name);context.getSharedPreferences("flux_runtime",0).edit().putString("name",deviceName).apply();nearby.close();hotspot.close();nearby=new Nearby(deviceName,()->files.secret,this::approve,this::say);hotspot=new HotspotLink(this);ip="";key="";selected="No receiver selected";}
 void startReceiver()throws Exception{
  if(receiving)return;receiving=true;
  try{startService();files.start();nearby.start();receiveMessage="Waiting for a sender";lastReceiveProgress="";notifyState();}
  catch(Exception e){receiving=false;nearby.stop();files.stopReceiving();stopIfIdle();throw e;}
 }
 void stopReceiver(){if(!receiving)return;receiving=false;hotspot.stopReceiver();nearby.stop();files.stopReceiving();receiveMessage="Receiver stopped";btReceiveMessage="Bluetooth receiver stopped";ui(a->a.restoreRuntime());notifyState();stopIfIdle();}
 void cancel(){if(!sending.get())return;cancelled.set(true);files.cancelSending();say("Send failed: cancellation requested");}
 void startSend(List<Uri> uris,String dst,String source,byte[] secret,Network network,int streams)throws Exception{
  if(!sending.compareAndSet(false,true))throw new IllegalStateException("Transfer already running");
  cancelled.set(false);try{startService();}catch(Exception e){sending.set(false);throw e;}
  List<Uri> list=new ArrayList<>(uris);lastSendProgress="";sendMessage="Sending "+list.size()+" file(s)…";notifyState();
  pool.submit(()->{
   ExecutorService lanes=Executors.newFixedThreadPool(Math.max(1,Math.min(streams,4)));AtomicInteger ok=new AtomicInteger();
   try{List<Future<?>> jobs=new ArrayList<>();for(Uri u:list)jobs.add(lanes.submit(()->{if(cancelled.get())return;try{files.send(u,dst,source,secret,network,cancelled);ok.incrementAndGet();}catch(Exception e){say("Send failed: "+e.getMessage());}}));for(Future<?> j:jobs)j.get();say("File queue: "+ok.get()+"/"+list.size()+" verified"+(cancelled.get()?" • cancelled":""));}
   catch(Exception e){say("Send failed: "+e.getMessage());}
   finally{lanes.shutdownNow();for(Uri u:list)try{context.getContentResolver().releasePersistableUriPermission(u,Intent.FLAG_GRANT_READ_URI_PERMISSION);}catch(Exception ignored){}main.post(()->{sending.set(false);notifyState();stopIfIdle();});}
  });
 }
 void paired(String dst,byte[] secret,String label){ip=dst;key=FileTransfer.encode(secret);selected=label;ui(a->{a.restoreRuntime();if(a.foreground&&a.page==1)a.pickFiles();});}
 void lost(){ip="";key="";selected="Connection lost";ui(a->a.restoreRuntime());}
 void destroyWork(){receiving=false;pairing.set(false);cancel();nearby.stop();hotspot.stopReceiver();hotspot.releaseNetwork();files.stopReceiving();receiveMessage="Receiver stopped";btReceiveMessage="Bluetooth receiver stopped";lost();notifyState();}
}
