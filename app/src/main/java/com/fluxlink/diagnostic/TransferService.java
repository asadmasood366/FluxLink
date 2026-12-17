package com.fluxlink.diagnostic;
import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;
import android.net.wifi.WifiManager;

public final class TransferService extends Service {
 static final String CHANNEL="fluxlink_transfer",STOP="com.fluxlink.STOP_TRANSFER";
 static final int ID=47632;
 TransferRuntime runtime;
 PowerManager.WakeLock wake;
 WifiManager.WifiLock wifiLock;
 boolean promoted;
 @Override public void onCreate(){
  super.onCreate();runtime=TransferRuntime.get(this);runtime.service=this;
  NotificationManager nm=getSystemService(NotificationManager.class);nm.createNotificationChannel(new NotificationChannel(CHANNEL,"Active file transfers",NotificationManager.IMPORTANCE_LOW));
 }
 Notification notification(){
  PendingIntent open=PendingIntent.getActivity(this,1,new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
  PendingIntent stop=PendingIntent.getService(this,2,new Intent(this,TransferService.class).setAction(STOP),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
  String title=runtime.sending.get()?"FluxLink • Sending files":runtime.receiving?"FluxLink • Receiving enabled":runtime.held?"FluxLink • Connection ready":"FluxLink • Connecting";
  String message=runtime.sending.get()?runtime.sendMessage:runtime.held?"Same receiver ready for another transfer":runtime.receiveMessage;
  return new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.stat_sys_upload).setContentTitle(title).setContentText(message).setStyle(new Notification.BigTextStyle().bigText(message)).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_PROGRESS).addAction(new Notification.Action.Builder(null,"Stop",stop).build()).build();
 }
 @Override public int onStartCommand(Intent intent,int flags,int startId){
  if(intent!=null&&STOP.equals(intent.getAction())){if(runtime.held){runtime.disconnectHeld();return START_NOT_STICKY;}runtime.destroyWork();if(!runtime.sending.get())finishIfIdle();return START_NOT_STICKY;}
  try{
   startForeground(ID,notification(),ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);promoted=true;
   if(wake==null){PowerManager pm=getSystemService(PowerManager.class);wake=pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"FluxLink:transfer");wake.setReferenceCounted(false);}if(!wake.isHeld())wake.acquire();
   try{if(wifiLock==null){WifiManager wm=(WifiManager)getApplicationContext().getSystemService(WIFI_SERVICE);wifiLock=wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF,"FluxLink:transfer");wifiLock.setReferenceCounted(false);}if(!wifiLock.isHeld())wifiLock.acquire();}catch(Exception ignored){}
   finishIfIdle();
  }catch(Exception e){runtime.say("Background service failed: "+e.getMessage());runtime.destroyWork();stopSelf();}
  return START_NOT_STICKY;
 }
 void refresh(){if(promoted)try{getSystemService(NotificationManager.class).notify(ID,notification());}catch(Exception ignored){}}
 void finishIfIdle(){if(!runtime.busy()){stopForeground(STOP_FOREGROUND_REMOVE);promoted=false;stopSelf();}}
 @Override public IBinder onBind(Intent i){return null;}
 @Override public void onDestroy(){if(runtime!=null&&runtime.service==this){runtime.service=null;if(runtime.busy())runtime.destroyWork();}if(wake!=null&&wake.isHeld())wake.release();if(wifiLock!=null&&wifiLock.isHeld())wifiLock.release();super.onDestroy();}
}
