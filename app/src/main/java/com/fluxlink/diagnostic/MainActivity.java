package com.fluxlink.diagnostic;
import android.app.*;
import android.os.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.net.wifi.*;
import android.net.*;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.content.res.ColorStateList;
import com.google.zxing.*;
import com.google.zxing.common.BitMatrix;
import android.graphics.BitmapFactory;
import com.google.zxing.common.HybridBinarizer;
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
 LinearLayout ui,peers,root,nav,nearbyList,manualPanel; FrameLayout content; ScrollView[] pages=new ScrollView[5]; TextView[] tabs=new TextView[4]; int page=0; TextView sendStatus,receiveStatus,receiveToggle,selectedStatus,homeStatus,scanStatus; ProgressBar sendProgress,receiveProgress; ImageView qr; EditText sendIp,sendKey; Nearby nearby; boolean receiving=false,scanning=false,foreground=false; final AtomicBoolean cancelled=new AtomicBoolean(); final int BG=0xff0b111b,CARD=0xff162131,INK=0xffedf4ff,MUTED=0xff9baec4,ACCENT=0xff60e6c0; String deviceName; TextView log,pairDisplay; EditText a,b,localA,localB,pair; Spinner seconds; FileTransfer transfers; Updater updater; volatile int preferredStreams=4; final Handler handler=new Handler(Looper.getMainLooper());
 WifiP2pManager mgr; WifiP2pManager.Channel ch;
 boolean registered=false; volatile ServerSocket server;
 final int PORT=47631, MAGIC=0x464c3031;
 final ExecutorService pool=Executors.newCachedThreadPool();
 final AtomicBoolean running=new AtomicBoolean();
 final Set<Socket> active=Collections.newSetFromMap(new ConcurrentHashMap<Socket,Boolean>());
 int dp(float v){return (int)(v*getResources().getDisplayMetrics().density+.5f);}
 GradientDrawable bg(int color,int radius){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));return d;}
 TextView text(String s,int size,int color,boolean bold){TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);if(bold)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);return t;}
 LinearLayout column(){LinearLayout l=new LinearLayout(this);l.setOrientation(1);return l;}
 void add(LinearLayout parent,View child,int top){LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(top);parent.addView(child,lp);}
 void say(String s){runOnUiThread(()->{if(isDestroyed())return;log.append(s+"\n");if(log.length()>20000)log.setText(log.getText().subSequence(log.length()-16000,log.length()));
  if(s.startsWith("Sending ")||s.startsWith("Sent and verified ")||s.startsWith("Send failed")||s.startsWith("File queue"))updateProgress(s,sendStatus,sendProgress);
  if(s.startsWith("Receiving ")||s.startsWith("Saved Downloads")||s.startsWith("File receive failed"))updateProgress(s,receiveStatus,receiveProgress);
 });}
 void updateProgress(String s,TextView label,ProgressBar bar){if(label==null)return;label.setText(s);if(s.startsWith("Sent and verified")||s.startsWith("Saved Downloads")){bar.setIndeterminate(false);bar.setProgress(100);}else if(s.contains("failed")||s.startsWith("File queue")){bar.setIndeterminate(false);}else{java.util.regex.Matcher m=java.util.regex.Pattern.compile("([0-9.]+) MB / ([0-9.]+) MB").matcher(s);if(m.find()){double total=Double.parseDouble(m.group(2));bar.setIndeterminate(total<=0);if(total>0)bar.setProgress((int)Math.min(100,100*Double.parseDouble(m.group(1))/total));}else bar.setIndeterminate(true);}}
 TextView actionButton(LinearLayout parent,String s,boolean primary,Runnable r){TextView v=text(s,16,primary?BG:INK,true);v.setGravity(Gravity.CENTER);v.setPadding(dp(16),dp(15),dp(16),dp(15));v.setBackground(bg(primary?ACCENT:CARD,15));v.setClickable(true);v.setFocusable(true);v.setOnClickListener(w->r.run());add(parent,v,10);return v;}
 void button(String s,Runnable r){actionButton(ui,s,false,r);}
 void section(String s){TextView t=text(s,18,INK,true);add(ui,t,24);}
 void desc(String s){TextView t=text(s,14,MUTED,false);t.setLineSpacing(dp(3),1);add(ui,t,6);}
 void heading(String s,String sub){add(ui,text(s,29,INK,true),8);desc(sub);}
 EditText field(String hint){EditText e=new EditText(this);e.setSingleLine(true);e.setTextColor(INK);e.setHintTextColor(MUTED);e.setTextSize(15);e.setHint(hint);e.setPadding(dp(14),dp(12),dp(14),dp(12));e.setBackground(bg(CARD,12));add(ui,e,10);return e;}
 String val(EditText e){return e.getText().toString().trim();}
 void card(String title,String sub,Runnable r){LinearLayout card=column();card.setPadding(dp(18),dp(20),dp(18),dp(20));card.setBackground(bg(CARD,20));add(card,text(title+"  ›",21,INK,true),0);add(card,text(sub,14,MUTED,false),7);add(ui,card,12);card.setClickable(true);card.setFocusable(true);card.setOnClickListener(v->r.run());}
 void newPage(int n){ScrollView s=new ScrollView(this);s.setFillViewport(true);ui=column();ui.setPadding(dp(20),dp(12),dp(20),dp(30));s.addView(ui);pages[n]=s;content.addView(s);s.setVisibility(View.GONE);}
 void showPage(int n){page=n;for(int k=0;k<pages.length;k++)pages[k].setVisibility(k==n?View.VISIBLE:View.GONE);for(int k=0;k<4;k++){boolean on=k==n||(n==4&&k==3);tabs[k].setTextColor(on?ACCENT:MUTED);tabs[k].setBackground(bg(on?CARD:BG,12));}if(n==1)scanNearby();if(n==2)updateReceive();if(n==0)refreshHome();}
 void refreshHome(){if(homeStatus!=null)homeStatus.setText((Nearby.addresses().isEmpty()?"Connect to Wi-Fi or hotspot":"Local network ready")+"  •  "+(receiving?"Receiving enabled":"Ready to share"));}
 ProgressBar progress(LinearLayout parent){ProgressBar p=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);p.setMax(100);p.setProgressTintList(ColorStateList.valueOf(ACCENT));p.setProgressBackgroundTintList(ColorStateList.valueOf(CARD));add(parent,p,10);return p;}
 void makeHome(){newPage(0);heading("Share at speed.","Private file sharing across your devices.");homeStatus=text("",14,ACCENT,true);add(ui,homeStatus,16);card("↑  Send files","Find a nearby device or scan its QR code.",()->showPage(1));card("↓  Receive files","Make this device available to receive.",()->showPage(2));card("⚡  Speed Lab","Benchmark and fine-tune your connection.",()->showPage(4));card("Settings","Device name, updates and network options.",()->showPage(3));}
 void makeSend(){newPage(1);heading("Send","Connect to the same Wi-Fi or hotspot.");scanStatus=text("Looking for receivers…",14,MUTED,false);add(ui,scanStatus,18);nearbyList=column();add(ui,nearbyList,4);actionButton(ui,"Refresh nearby devices",false,this::scanNearby);actionButton(ui,"Scan receiver QR",true,this::openScanner);actionButton(ui,"Scan QR from image",false,()->{Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.setType("image/*");i.addCategory(Intent.CATEGORY_OPENABLE);startActivityForResult(i,79);});selectedStatus=text("No receiver selected",15,ACCENT,true);add(ui,selectedStatus,22);actionButton(ui,"Choose files",true,this::pickFiles);actionButton(ui,"Manual connection",false,()->manualPanel.setVisibility(manualPanel.getVisibility()==View.VISIBLE?View.GONE:View.VISIBLE));LinearLayout original=ui;manualPanel=column();add(ui,manualPanel,8);ui=manualPanel;sendIp=field("Receiver IP address");sendKey=field("Receiver pairing code");manualPanel.setVisibility(View.GONE);ui=original;section("Transfer");sendStatus=text("Nothing sending yet",15,MUTED,false);add(ui,sendStatus,6);sendProgress=progress(ui);actionButton(ui,"Cancel sending",false,()->{cancelled.set(true);transfers.cancelSending();sendStatus.setText("Cancellation requested");});}
 void makeReceive(){newPage(2);heading("Receive","Allow another FluxLink device to find you.");receiveToggle=actionButton(ui,"Start receiving",true,this::toggleReceiver);pairDisplay=text("",14,MUTED,false);pairDisplay.setTextIsSelectable(true);add(ui,pairDisplay,12);qr=new ImageView(this);qr.setAdjustViewBounds(true);qr.setScaleType(ImageView.ScaleType.FIT_CENTER);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(dp(220),dp(220));lp.gravity=Gravity.CENTER_HORIZONTAL;lp.topMargin=dp(16);ui.addView(qr,lp);qr.setVisibility(View.GONE);actionButton(ui,"Copy connection details",false,()->{if(transfers.secret!=null)((android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("FluxLink connection",qrPayload()));else toast("Start receiving first");});section("Incoming transfer");receiveStatus=text("Waiting for a connection",15,MUTED,false);add(ui,receiveStatus,6);receiveProgress=progress(ui);desc("Files are saved in Downloads / FluxLink.");}
 void makeSettings(){newPage(3);heading("Settings","Manage this device and FluxLink.");section("Your device");EditText name=field("Device name");name.setText(deviceName);actionButton(ui,"Save device name",false,()->{String n=Nearby.clean(val(name));if(receiving){toast("Stop receiving before changing name");return;}deviceName=n;getPreferences(0).edit().putString("name",n).apply();nearby.close();nearby=new Nearby(n,()->transfers.secret,this::approve,this::say);toast("Device name saved");});section("App updates");TextView updateStatus=text("",15,MUTED,false);add(ui,updateStatus,8);updater=new Updater(this,updateStatus,()->running.get()||pairingUi.get()||server!=null||transfers.listener!=null);updateStatus.setText("Installed "+updater.current());Switch automatic=new Switch(this);automatic.setText("Automatic update checks");automatic.setTextColor(INK);automatic.setChecked(updater.automatic());add(ui,automatic,12);automatic.setOnCheckedChangeListener((v,on)->updater.automatic(on));button("Check for updates now",()->updater.check(true));button("Download available update",()->updater.download());button("Install downloaded update",()->updater.installDownloaded());section("Connections");button("Open hotspot settings",()->{try{startActivity(new Intent("android.settings.TETHER_SETTINGS"));}catch(Exception e){startActivity(new Intent(Settings.ACTION_WIRELESS_SETTINGS));}});button("Speed Lab / advanced tools",()->showPage(4));}
 void makeLab(){newPage(4);heading("Speed Lab","Experimental network diagnostics. Not needed for sharing.");button("Back to settings",()->showPage(3));section("Benchmark");button("Start benchmark receiver",this::startServer);button("Stop benchmark receiver",this::stopServer);a=field("Destination A IPv4");localA=field("Source A IPv4 (optional)");b=field("Destination B IPv4 (dual test)");localB=field("Source B IPv4 (dual test)");button("Find gateway / direct group owner",this::suggestAddresses);seconds=new Spinner(this);ArrayAdapter<String> durations=new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,new String[]{"10 seconds","30 seconds","60 seconds"});seconds.setAdapter(durations);add(ui,seconds,12);button("Auto tune • 1, 2, 4, 8 streams",()->test(false,0));for(int n:new int[]{1,2,4,8,16})button("Benchmark A • "+n+" stream(s)",()->test(false,n));button("Benchmark A+B • 2 streams each",()->test(true,2));section("Wi-Fi Direct");button("Show network interfaces",this::info);button("Discover Wi-Fi Direct peers",()->{if(permit()&&mgr!=null)mgr.discoverPeers(ch,action("Discovery"));});button("Refresh peers / group info",()->{if(permit())refresh();});button("Create direct group • automatic channel",()->create(0));button("Create 5 GHz direct group",()->create(2));button("Create 6 GHz direct group • try channels",()->create(3));button("5 GHz channel options",()->chooseFrequency(false));button("6 GHz channel options (experimental)",()->chooseFrequency(true));button("Remove direct group",()->{if(permit()&&mgr!=null)mgr.removeGroup(ch,action("Remove group"));});peers=column();add(ui,peers,8);section("Results / activity log");button("Clear log",()->log.setText(""));add(ui,log,8);}
 @Override public void onCreate(Bundle state){
  super.onCreate(state);getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);getWindow().setStatusBarColor(BG);getWindow().setNavigationBarColor(BG);
  root=column();root.setBackgroundColor(BG);if(Build.VERSION.SDK_INT>=30)root.setOnApplyWindowInsetsListener((v,insets)->{android.graphics.Insets safe=insets.getInsets(android.view.WindowInsets.Type.systemBars()|android.view.WindowInsets.Type.displayCutout());v.setPadding(safe.left,safe.top,safe.right,safe.bottom);return insets;});if(Build.VERSION.SDK_INT<30)root.setOnApplyWindowInsetsListener((v,insets)->{v.setPadding(0,insets.getSystemWindowInsetTop(),0,insets.getSystemWindowInsetBottom());return insets;});
  setContentView(root);root.requestApplyInsets();TextView brand=text("FLUXLINK",18,ACCENT,true);brand.setLetterSpacing(.14f);brand.setPadding(dp(20),dp(12),dp(20),dp(6));root.addView(brand);content=new FrameLayout(this);root.addView(content,new LinearLayout.LayoutParams(-1,0,1));
  nav=new LinearLayout(this);nav.setPadding(dp(8),dp(5),dp(8),dp(8));root.addView(nav);String[] names={"⌂\nHome","↑\nSend","↓\nReceive","⚙\nSettings"};for(int k=0;k<4;k++){final int n=k;TextView tab=text(names[k],14,MUTED,true);tab.setGravity(Gravity.CENTER);tab.setPadding(0,dp(7),0,dp(7));tab.setOnClickListener(v->showPage(n));nav.addView(tab,new LinearLayout.LayoutParams(0,-2,1));tabs[k]=tab;}
  log=text("",13,MUTED,false);log.setTextIsSelectable(true);transfers=new FileTransfer(getContentResolver(),this::say);deviceName=Nearby.clean(getPreferences(0).getString("name",Build.MODEL));nearby=new Nearby(deviceName,()->transfers.secret,this::approve,this::say);
  mgr=(WifiP2pManager)getSystemService(WIFI_P2P_SERVICE);if(mgr!=null)ch=mgr.initialize(this,getMainLooper(),null);
  makeHome();makeSend();makeReceive();makeSettings();makeLab();showPage(0);
  if(mgr!=null){IntentFilter f=new IntentFilter();f.addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION);f.addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION);if(Build.VERSION.SDK_INT>=33)registerReceiver(receiver,f,Context.RECEIVER_EXPORTED);else registerReceiver(receiver,f);registered=true;}
  permit();info();
 }
 void toast(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
 void toggleReceiver(){if(receiving){nearby.stop();transfers.stop();receiving=false;updateReceive();receiveStatus.setText("Receiver stopped");refreshHome();return;}try{transfers.start();nearby.start();receiving=true;receiveStatus.setText("Waiting for a sender");receiveProgress.setProgress(0);updateReceive();refreshHome();}catch(Exception e){nearby.stop();transfers.stop();receiving=false;updateReceive();toast("Unable to start receiver: "+e.getMessage());}}
 String qrPayload(){return "FLUX4|"+String.join(",",Nearby.addresses())+"|"+FileTransfer.encode(transfers.secret);}
 void updateReceive(){receiveToggle.setText(receiving?"Stop receiving":"Start receiving");receiveToggle.setBackground(bg(receiving?CARD:ACCENT,15));receiveToggle.setTextColor(receiving?INK:BG);
  if(!receiving||transfers.secret==null){qr.setVisibility(View.GONE);pairDisplay.setText("Start receiving to show your QR and connection details.");return;}List<String> ips=Nearby.addresses();pairDisplay.setText(deviceName+"\n"+(ips.isEmpty()?"No local IPv4 address":String.join("  •  ",ips))+"\nManual code: "+FileTransfer.encode(transfers.secret));
  try{BitMatrix m=new MultiFormatWriter().encode(qrPayload(),BarcodeFormat.QR_CODE,512,512);Bitmap bmp=Bitmap.createBitmap(512,512,Bitmap.Config.ARGB_8888);int[] px=new int[512*512];for(int y=0;y<512;y++)for(int x=0;x<512;x++)px[y*512+x]=m.get(x,y)?0xff000000:0xffffffff;bmp.setPixels(px,0,512,0,0,512,512);qr.setImageBitmap(bmp);qr.setVisibility(View.VISIBLE);}catch(Exception e){qr.setVisibility(View.GONE);}
 }
 List<String> gateways(){List<String> result=new ArrayList<>();try{ConnectivityManager cm=(ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);for(Network net:cm.getAllNetworks()){NetworkCapabilities caps=cm.getNetworkCapabilities(net);if(caps==null||!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))continue;LinkProperties lp=cm.getLinkProperties(net);if(lp!=null)for(RouteInfo route:lp.getRoutes())if(route.isDefaultRoute()&&route.getGateway() instanceof Inet4Address)result.add(route.getGateway().getHostAddress());}}catch(Exception ignored){}return result;}
 void scanNearby(){if(scanning||isDestroyed())return;scanning=true;scanStatus.setText("Looking for nearby receivers…");nearbyList.removeAllViews();List<String> extra=gateways();if(ip(val(sendIp)))extra.add(val(sendIp));extra.add("192.168.49.1");pool.submit(()->{try{List<Nearby.Peer> found=Nearby.discover(extra);runOnUiThread(()->{if(isDestroyed())return;scanning=false;scanStatus.setText(found.isEmpty()?"No receivers found. Start Receive on the other device, or scan its QR.":found.size()+" nearby connection(s)");for(Nearby.Peer peer:found)actionButton(nearbyList,peer.name+"  ›\n"+peer.ip,false,()->pairWith(peer));});}catch(Exception e){runOnUiThread(()->{scanning=false;scanStatus.setText("Discovery unavailable. Scan QR or use manual connection.");});}});}
 boolean approve(String other,String code)throws Exception{CompletableFuture<Boolean> answer=new CompletableFuture<>();runOnUiThread(()->{if(!foreground||isFinishing()||isDestroyed()){answer.complete(false);return;}AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Connect with "+other+"?").setMessage("Compare this code on BOTH screens:\n\n"+code+"\n\nOnly approve if both codes match.").setPositiveButton("Codes match",(d,w)->answer.complete(true)).setNegativeButton("Decline",(d,w)->answer.complete(false)).setOnCancelListener(d->answer.complete(false)).show();handler.postDelayed(()->{if(!answer.isDone()){answer.complete(false);dialog.dismiss();}},54000);});try{return answer.get(55,TimeUnit.SECONDS);}catch(TimeoutException e){return false;}}
 void pairWith(Nearby.Peer peer){if(running.get()||!pairingUi.compareAndSet(false,true)){toast("Another operation is active");return;}selectedStatus.setText("Connecting to "+peer.name+"…");pool.submit(()->{try{byte[] k=nearby.pair(peer.ip,this::approve);runOnUiThread(()->{if(isDestroyed())return;sendIp.setText(peer.ip);sendKey.setText(FileTransfer.encode(k));selectedStatus.setText("Connected to "+peer.name+"  ✓");if(foreground&&page==1)pickFiles();});}catch(Exception e){runOnUiThread(()->{selectedStatus.setText("Connection declined or unavailable. Try QR.");toast("Pairing: "+e.getMessage());});}finally{pairingUi.set(false);}});}
 final AtomicBoolean pairingUi=new AtomicBoolean();
 void openScanner(){
  if(checkSelfPermission(android.Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{android.Manifest.permission.CAMERA},78);return;}
  try{startActivityForResult(new Intent(this,QrScannerActivity.class),78);}catch(Exception e){toast("Camera scanner unavailable. Use Scan QR from image or nearby devices.");}
 }
 @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results){super.onRequestPermissionsResult(request,permissions,results);if(request==78){if(results.length>0&&results[0]==PackageManager.PERMISSION_GRANTED)openScanner();else toast("Camera permission denied. Use nearby devices or Scan QR from image.");}}
 void decodeQrImage(Uri uri){pool.submit(()->{try{
  BitmapFactory.Options opts=new BitmapFactory.Options();opts.inJustDecodeBounds=true;try(InputStream in=getContentResolver().openInputStream(uri)){BitmapFactory.decodeStream(in,null,opts);}opts.inSampleSize=1;while(Math.max(opts.outWidth,opts.outHeight)/opts.inSampleSize>2048)opts.inSampleSize*=2;opts.inJustDecodeBounds=false;Bitmap bmp;try(InputStream in=getContentResolver().openInputStream(uri)){bmp=BitmapFactory.decodeStream(in,null,opts);}if(bmp==null)throw new IOException("Cannot read image");
  int w=bmp.getWidth(),h=bmp.getHeight();int[] pixels=new int[w*h];bmp.getPixels(pixels,0,w,0,0,w,h);bmp.recycle();Map<DecodeHintType,Object> hints=new EnumMap<>(DecodeHintType.class);hints.put(DecodeHintType.POSSIBLE_FORMATS,Collections.singletonList(BarcodeFormat.QR_CODE));hints.put(DecodeHintType.TRY_HARDER,true);
  String raw=new MultiFormatReader().decode(new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(w,h,pixels))),hints).getText();runOnUiThread(()->{if(!isDestroyed())readQr(raw);});
 }catch(Exception e){runOnUiThread(()->toast("No readable QR found in this image."));}});}
 void readQr(String raw){try{String[] parts=raw.split("\\|",-1);if(parts.length!=3||!parts[0].equals("FLUX4"))throw new Exception("Not a FluxLink QR");FileTransfer.decode(parts[2]);String choice="";for(String ip:parts[1].split(","))if(ip(ip)){if(choice.isEmpty())choice=ip;if(!bestSource(ip).isEmpty()){choice=ip;break;}}if(choice.isEmpty())throw new Exception("No receiver address");sendIp.setText(choice);sendKey.setText(parts[2]);selectedStatus.setText("Receiver paired  ✓");pickFiles();}catch(Exception e){toast("Invalid connection QR: "+e.getMessage());}}
 @Override public void onBackPressed(){if(page!=0)showPage(0);else super.onBackPressed();}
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
  if(!ip(val(sendIp))){toast("Select a receiver or scan its QR first");return;}try{FileTransfer.decode(val(sendKey));}catch(Exception e){toast("Pair with receiver first");return;}if(running.get()){toast("Another transfer or benchmark is running");return;}
  Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.setType("*/*");i.addCategory(Intent.CATEGORY_OPENABLE);i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);startActivityForResult(i,77);
 }
 @Override protected void onActivityResult(int req,int result,Intent data){super.onActivityResult(req,result,data);if(req==78){if(result==RESULT_OK&&data!=null){String raw=data.getStringExtra(QrScannerActivity.RESULT);if(raw!=null)readQr(raw);}return;}if(req==79){if(result==RESULT_OK&&data!=null&&data.getData()!=null)decodeQrImage(data.getData());return;}if(req!=77||result!=RESULT_OK||data==null)return;
  List<Uri> files=new ArrayList<>();if(data.getClipData()!=null){for(int j=0;j<data.getClipData().getItemCount();j++)files.add(data.getClipData().getItemAt(j).getUri());}else if(data.getData()!=null)files.add(data.getData());if(files.isEmpty())return;
  String dst=val(sendIp);final String source=bestSource(dst);byte[] key;try{key=FileTransfer.decode(val(sendKey));}catch(Exception e){toast("Invalid pairing code");return;}
  if(!running.compareAndSet(false,true)){toast("Another transfer or benchmark is running");return;}
  cancelled.set(false);sendStatus.setText("Sending "+files.size()+" file(s)…");sendProgress.setIndeterminate(true);
  pool.submit(()->{ExecutorService lanes=Executors.newFixedThreadPool(Math.max(1,Math.min(preferredStreams,4)));AtomicInteger ok=new AtomicInteger();try{List<Future<?>> jobs=new ArrayList<>();for(Uri uri:files)jobs.add(lanes.submit(()->{if(cancelled.get())return;try{transfers.send(uri,dst,source,key);ok.incrementAndGet();}catch(Exception e){say("Send failed: "+e.getMessage());}}));for(Future<?> job:jobs)job.get();say("File queue: "+ok.get()+"/"+files.size()+" verified"+(cancelled.get()?" • cancelled":""));}catch(Exception e){say("Send failed: "+e.getMessage());}finally{lanes.shutdownNow();running.set(false);}});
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
 @Override protected void onResume(){super.onResume();foreground=true;if(updater!=null)updater.autoCheck();if(page==0)refreshHome();if(page==2)updateReceive();}
 @Override protected void onPause(){foreground=false;super.onPause();}
 @Override protected void onDestroy(){handler.removeCallbacksAndMessages(null);if(nearby!=null)nearby.close();if(transfers!=null)transfers.close();stopServer();if(registered)unregisterReceiver(receiver);pool.shutdownNow();super.onDestroy();}
}
