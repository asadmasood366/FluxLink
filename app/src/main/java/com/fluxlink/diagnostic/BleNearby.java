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
 volatile boolean scanning,visible; String scanState="Ready to discover",visibilityState="Not visible"; int generation; int advertiseGeneration; long scanStart; int packets,compatiblePackets; boolean primaryOnly=true;
 final Map<String,Peer> peers=new HashMap<>();
 static final class Peer{
  final BluetoothDevice device;final int psm,rssi;final String name;final long seen;
  Peer(BluetoothDevice d,int p,int r,String n){device=d;psm=p;rssi=r;name=n;seen=SystemClock.elapsedRealtime();}
 }
 BleNearby(TransferRuntime r){runtime=r;main=r.main;BluetoothManager bm=r.context.getSystemService(BluetoothManager.class);bt=bm==null?null:bm.getAdapter();}
 AdvertiseCallback advertising;
 void advertise(){
  if(listener!=null||!runtime.receiving)return;if(bt==null){visibilityState="Bluetooth unavailable";refreshVisibility();return;}
  try{
   if(!bt.isEnabled()){visibilityState="Bluetooth is off";refreshVisibility();return;}advertiser=bt.getBluetoothLeAdvertiser();if(advertiser==null){visibilityState="BLE advertising unsupported";refreshVisibility();return;}visibilityState="Starting visibility…";refreshVisibility();
   BluetoothServerSocket s=bt.listenUsingInsecureL2capChannel();listener=s;int psm=s.getPsm();byte[] name=Nearby.clean(runtime.deviceName).getBytes(StandardCharsets.UTF_8);int n=Math.min(8,name.length);while(n>0&&n<name.length&&(name[n]&0xc0)==0x80)n--;byte[] data=new byte[2+n];data[0]=(byte)(psm>>8);data[1]=(byte)psm;System.arraycopy(name,0,data,2,n);
   final int g=++advertiseGeneration;
   advertising=new AdvertiseCallback(){@Override public void onStartSuccess(AdvertiseSettings settings){main.post(()->{if(g==advertiseGeneration){visible=true;visibilityState="Visible to nearby devices";refreshVisibility();runtime.btReceiveMessage="Visible to nearby FluxLink devices";runtime.ui(a->a.btReceiveStatus.setText(runtime.btReceiveMessage));}});}@Override public void onStartFailure(int code){main.post(()->{if(g==advertiseGeneration){stopAdvertising();visibilityState="BLE visibility failed ("+code+") • retry";refreshVisibility();runtime.say("BLE advertising unavailable ("+code+"); Wi-Fi and Classic Bluetooth remain available.");}});}};
   // The PSM must be present in the primary packet, not only in an optional scan response.
   AdvertiseData primary=new AdvertiseData.Builder().addServiceData(UUID9,data).build();
   AdvertiseData response=new AdvertiseData.Builder().addServiceUuid(UUID9).build();
   advertiser.startAdvertising(new AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY).setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH).setConnectable(true).build(),primary,response,advertising);
   runtime.pool.submit(()->{while(listener==s&&runtime.receiving)try{BluetoothSocket socket=s.accept();runtime.hotspot.acceptBle(socket);}catch(IOException e){main.post(()->{if(listener==s){stopAdvertising();visibilityState="BLE listener stopped • retry";refreshVisibility();}});break;}catch(Exception e){runtime.say("BLE receiver: "+e.getMessage());}});
  }catch(Exception e){stopAdvertising();visibilityState="BLE visibility unavailable • use Wi-Fi or Classic Bluetooth";refreshVisibility();runtime.say("Automatic BLE visibility unavailable: "+e.getMessage());}
 }
 void refreshVisibility(){runtime.ui(a->a.refreshDiscoveryHud());}
 void stopAdvertising(){visible=false;visibilityState="Not visible";refreshVisibility();++advertiseGeneration;try{if(advertiser!=null&&advertising!=null)advertiser.stopAdvertising(advertising);}catch(Exception ignored){}advertising=null;BluetoothServerSocket s=listener;listener=null;if(s!=null)try{s.close();}catch(Exception ignored){}}
 ScanCallback callback;
 void scan(){
  if(scanning)return;if(bt==null){scanState="Bluetooth unavailable";publish();return;}
  try{if(!bt.isEnabled()){scanState="Bluetooth is off";publish();return;}scanner=bt.getBluetoothLeScanner();if(scanner==null){scanState="BLE scanner unavailable";publish();return;}scanning=true;scanStart=SystemClock.elapsedRealtime();packets=0;compatiblePackets=0;scanState="Searching nearby";int g=++generation;peers.clear();publish();
   callback=new ScanCallback(){@Override public void onScanResult(int type,ScanResult result){main.post(()->{if(scanning&&g==generation)found(result);});}@Override public void onBatchScanResults(List<ScanResult> results){main.post(()->{if(scanning&&g==generation)for(ScanResult result:results)found(result);});}@Override public void onScanFailed(int code){main.post(()->{if(g==generation){stopScan();scanState="Scan unavailable • retry";publish();runtime.say("BLE scan unavailable ("+code+")");}});}};
   // Foreground software filtering works with both old split advertisements and new primary service data.
   scanner.startScan(Collections.emptyList(),new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).setReportDelay(0).build(),callback);
   main.postDelayed(()->tick(g),750);
  }catch(Exception e){stopScan();scanState="Bluetooth permission or scan unavailable";publish();}
 }
 void found(ScanResult result){try{packets++;
  ScanRecord record=result.getScanRecord();if(record==null)return;byte[] d=record.getServiceData(UUID9);if(d==null||d.length<2)return;int psm=((d[0]&255)<<8)|(d[1]&255);if(psm<128||psm>255)return;compatiblePackets++;
  BluetoothDevice device=result.getDevice();String name=Nearby.clean(new String(d,2,d.length-2,StandardCharsets.UTF_8));try{String full=device.getName();if(full!=null&&!full.isEmpty()&&(name.equals("FluxLink device")||full.startsWith(name)))name=Nearby.clean(full);}catch(Exception ignored){}
  Peer previous=peers.get(device.getAddress());int signal=previous==null?result.getRssi():Math.round(previous.rssi*.65f+result.getRssi()*.35f);peers.put(device.getAddress(),new Peer(device,psm,signal,name));if(previous==null)publish();
 }catch(Exception ignored){}}
 void tick(int g){if(!scanning||generation!=g)return;long now=SystemClock.elapsedRealtime();if(peers.isEmpty()&&now-scanStart>10000)scanState=packets==0?"No BLE packets received • check Bluetooth permissions":"No FluxLink advertisements yet • check receiver visibility";else scanState="Searching nearby";peers.values().removeIf(p->now-p.seen>10000);publish();main.postDelayed(()->tick(g),1500);}
 void publish(){ArrayList<Peer> list=new ArrayList<>(peers.values());list.sort((a,b)->Integer.compare(b.rssi,a.rssi));runtime.ui(a->a.showBlePeers(list));}
 void bluetoothOff(){stopScan();peers.clear();scanState="Bluetooth is off";publish();stopAdvertising();visibilityState="Bluetooth is off";refreshVisibility();}
 void stopScan(){++generation;scanning=false;scanState="Scan paused";try{if(scanner!=null&&callback!=null)scanner.stopScan(callback);}catch(Exception ignored){}callback=null;}
}
