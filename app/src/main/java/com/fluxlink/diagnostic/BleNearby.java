package com.fluxlink.diagnostic;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.os.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

final class BleNearby {
 static final ParcelUuid UUID9=ParcelUuid.fromString("28c162c9-84ac-4711-932f-29cd0a12fe09");
 final TransferRuntime runtime;final Handler main;final BluetoothAdapter bt;
 volatile BluetoothServerSocket listener; BluetoothLeAdvertiser advertiser; BluetoothLeScanner scanner;
 volatile boolean scanning; int generation; int advertiseGeneration;
 final Map<String,Peer> peers=new HashMap<>();
 static final class Peer{
  final BluetoothDevice device;final int psm,rssi;final String name;final long seen;
  Peer(BluetoothDevice d,int p,int r,String n){device=d;psm=p;rssi=r;name=n;seen=SystemClock.elapsedRealtime();}
 }
 BleNearby(TransferRuntime r){runtime=r;main=r.main;BluetoothManager bm=r.context.getSystemService(BluetoothManager.class);bt=bm==null?null:bm.getAdapter();}
 AdvertiseCallback advertising;
 void advertise(){
  if(listener!=null||!runtime.receiving||bt==null)return;
  try{
   if(!bt.isEnabled())return;advertiser=bt.getBluetoothLeAdvertiser();if(advertiser==null)return;
   BluetoothServerSocket s=bt.listenUsingInsecureL2capChannel();listener=s;int psm=s.getPsm();byte[] name=Nearby.clean(runtime.deviceName).getBytes(StandardCharsets.UTF_8);int n=Math.min(10,name.length);byte[] data=new byte[2+n];data[0]=(byte)(psm>>8);data[1]=(byte)psm;System.arraycopy(name,0,data,2,n);
   final int g=++advertiseGeneration;
   advertising=new AdvertiseCallback(){@Override public void onStartSuccess(AdvertiseSettings settings){main.post(()->{if(g==advertiseGeneration){runtime.btReceiveMessage="Visible to nearby FluxLink devices";runtime.ui(a->a.btReceiveStatus.setText(runtime.btReceiveMessage));}});}@Override public void onStartFailure(int code){main.post(()->{if(g==advertiseGeneration){stopAdvertising();runtime.say("BLE advertising unavailable ("+code+"); Wi-Fi and Classic Bluetooth remain available.");}});}};
   AdvertiseData primary=new AdvertiseData.Builder().addServiceUuid(UUID9).build();
   AdvertiseData response=new AdvertiseData.Builder().addServiceData(UUID9,data).build();
   advertiser.startAdvertising(new AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY).setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH).setConnectable(true).build(),primary,response,advertising);
   runtime.pool.submit(()->{while(listener==s&&runtime.receiving)try{BluetoothSocket socket=s.accept();runtime.hotspot.acceptBle(socket);}catch(IOException e){break;}catch(Exception e){runtime.say("BLE receiver: "+e.getMessage());}});
  }catch(Exception e){stopAdvertising();runtime.say("Automatic BLE visibility unavailable: "+e.getMessage());}
 }
 void stopAdvertising(){++advertiseGeneration;try{if(advertiser!=null&&advertising!=null)advertiser.stopAdvertising(advertising);}catch(Exception ignored){}advertising=null;BluetoothServerSocket s=listener;listener=null;if(s!=null)try{s.close();}catch(Exception ignored){}}
 ScanCallback callback;
 void scan(){
  if(scanning||bt==null)return;
  try{if(!bt.isEnabled())return;scanner=bt.getBluetoothLeScanner();if(scanner==null)return;scanning=true;int g=++generation;peers.clear();publish();
   callback=new ScanCallback(){@Override public void onScanResult(int type,ScanResult result){main.post(()->{if(scanning&&g==generation)found(result);});}@Override public void onBatchScanResults(List<ScanResult> results){main.post(()->{if(scanning&&g==generation)for(ScanResult result:results)found(result);});}@Override public void onScanFailed(int code){main.post(()->{if(g==generation){stopScan();runtime.say("BLE scan unavailable ("+code+")");}});}};
   scanner.startScan(Collections.singletonList(new ScanFilter.Builder().setServiceUuid(UUID9).build()),new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).setReportDelay(0).build(),callback);
   main.postDelayed(()->tick(g),1500);
  }catch(Exception e){stopScan();}
 }
 void found(ScanResult result){try{
  ScanRecord record=result.getScanRecord();if(record==null)return;byte[] d=record.getServiceData(UUID9);if(d==null||d.length<2)return;int psm=((d[0]&255)<<8)|(d[1]&255);if(psm<128||psm>255)return;
  BluetoothDevice device=result.getDevice();String name=Nearby.clean(new String(d,2,d.length-2,StandardCharsets.UTF_8));try{String full=device.getName();if(full!=null&&!full.isEmpty())name=Nearby.clean(full);}catch(Exception ignored){}
  peers.put(device.getAddress(),new Peer(device,psm,result.getRssi(),name));
 }catch(Exception ignored){}}
 void tick(int g){if(!scanning||generation!=g)return;long now=SystemClock.elapsedRealtime();peers.values().removeIf(p->now-p.seen>10000);publish();main.postDelayed(()->tick(g),1500);}
 void publish(){ArrayList<Peer> list=new ArrayList<>(peers.values());list.sort((a,b)->Integer.compare(b.rssi,a.rssi));runtime.ui(a->a.showBlePeers(list));}
 void stopScan(){++generation;scanning=false;try{if(scanner!=null&&callback!=null)scanner.stopScan(callback);}catch(Exception ignored){}callback=null;}
}
