package com.fluxlink.diagnostic;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.widget.TextView;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

public final class Updater {
 static final String REPO="asadmasood366/FluxLink";
 static final String API="https://api.github.com/repos/"+REPO+"/releases/latest";
 static final String RELEASE_PREFIX="https://github.com/"+REPO+"/releases/download/";
 static final String APK="FluxLink.apk";
 static final String MIME="application/vnd.android.package-archive";
 static final long MAX_APK=128L*1024*1024;
 static final long CHECK_INTERVAL=6L*60*60*1000;
 final Activity activity;final TextView status;final BooleanSupplier busy;
 final SharedPreferences prefs;final AtomicBoolean working=new AtomicBoolean();
 volatile Release available;
 Updater(Activity activity,TextView status,BooleanSupplier busy){this.activity=activity;this.status=status;this.busy=busy;this.prefs=activity.getSharedPreferences("flux_updates",Context.MODE_PRIVATE);}
 boolean automatic(){return prefs.getBoolean("auto",true);}
 void automatic(boolean enabled){prefs.edit().putBoolean("auto",enabled).apply();if(enabled)autoCheck();}
 void autoCheck(){if(automatic()&&!busy.getAsBoolean()&&System.currentTimeMillis()-prefs.getLong("last",0)>=CHECK_INTERVAL)check(false);}
 void ui(Runnable r){activity.runOnUiThread(()->{if(!activity.isFinishing()&&!activity.isDestroyed())r.run();});}
 void status(String s){ui(()->status.setText(s));}
 PackageInfo installed()throws Exception{return activity.getPackageManager().getPackageInfo(activity.getPackageName(),PackageManager.GET_SIGNING_CERTIFICATES);}
 String current(){try{return installed().versionName;}catch(Exception e){return "unknown";}}
 static final class Release {
  final String tag,apk,hash,notes;final long code,size;
  Release(String tag,String apk,String hash,String notes,long code,long size){this.tag=tag;this.apk=apk;this.hash=hash;this.notes=notes;this.code=code;this.size=size;}
 }
 static HttpURLConnection open(String url)throws Exception{
  URL u=new URL(url);
  for(int i=0;i<6;i++){
   String host=u.getHost().toLowerCase(Locale.ROOT);
   if(!"https".equals(u.getProtocol())||!(host.equals("api.github.com")||host.equals("github.com")||host.equals("release-assets.githubusercontent.com")||host.equals("objects.githubusercontent.com")))throw new IOException("Untrusted update URL");
   HttpURLConnection c=(HttpURLConnection)u.openConnection();c.setInstanceFollowRedirects(false);c.setConnectTimeout(12000);c.setReadTimeout(20000);c.setRequestProperty("User-Agent","FluxLink-Updater");
   int code=c.getResponseCode();if(code>=300&&code<400){String loc=c.getHeaderField("Location");c.disconnect();if(loc==null)throw new IOException("Missing redirect");u=new URL(u,loc);continue;}return c;
  }
  throw new IOException("Too many redirects");
 }
 static byte[] bytes(HttpURLConnection c,int max)throws Exception{
  try{int code=c.getResponseCode();if(code!=200)throw new IOException("HTTP "+code);try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1){if(out.size()+n>max)throw new IOException("Response too large");out.write(b,0,n);}return out.toByteArray();}}finally{c.disconnect();}
 }
 static Release latest()throws Exception{
  HttpURLConnection c=open(API);if(c.getResponseCode()==404){c.disconnect();return null;}
  JSONObject j=new JSONObject(new String(bytes(c,1024*1024),StandardCharsets.UTF_8));String tag=j.getString("tag_name");
  if(j.optBoolean("draft")||j.optBoolean("prerelease")||!tag.matches("v[0-9]+\\.[0-9]+\\.[0-9]+"))throw new IOException("Unexpected release version");
  long code=Long.parseLong(tag.substring(tag.lastIndexOf('.')+1));String apk=null,hash=null;long size=0;JSONArray assets=j.getJSONArray("assets");
  for(int i=0;i<assets.length();i++){JSONObject a=assets.getJSONObject(i);String name=a.getString("name"),url=a.getString("browser_download_url");if(!url.equals(RELEASE_PREFIX+tag+"/"+name))continue;if(APK.equals(name)){apk=url;size=a.getLong("size");}else if("SHA256SUMS.txt".equals(name))hash=url;}
  if(apk==null||hash==null||size<=0||size>MAX_APK)throw new IOException("Release does not contain a valid APK and checksum");
  return new Release(tag,apk,hash,j.optString("body",""),code,size);
 }
 void check(boolean manual){
  if(busy.getAsBoolean()){if(manual)status("Finish the current transfer or benchmark first.");return;}
  if(!working.compareAndSet(false,true))return;
  status("Installed "+current()+" • checking GitHub…");
  new Thread(()->{try{Release r=latest();long now=installed().getLongVersionCode();prefs.edit().putLong("last",System.currentTimeMillis()).apply();if(r==null){available=null;status("Installed "+current()+" • no signed public release yet");return;}if(r.code<=now){available=null;status("Installed "+current()+" • up to date");return;}available=r;status("Installed "+current()+" • "+r.tag+" available");ui(()->new AlertDialog.Builder(activity).setTitle("FluxLink update "+r.tag).setMessage("A newer release is available.\n\n"+(r.notes.length()>1500?r.notes.substring(0,1500):r.notes)+"\n\nDownload and verify the APK? Android will ask you to confirm installation.").setNegativeButton("Later",null).setPositiveButton("Download",(d,w)->download()).show());}catch(Exception e){status("Update check unavailable: "+e.getMessage()+" (Internet required)");}finally{working.set(false);}},"flux-update-check").start();
 }
 static File apkFile(Context c){return new File(c.getCacheDir(),"fluxlink-update.apk");}
 static String hex(byte[] b){StringBuilder s=new StringBuilder();for(byte x:b)s.append(String.format(Locale.ROOT,"%02x",x&255));return s.toString();}
 static Set<String> signatures(PackageInfo p)throws Exception{
  if(p.signingInfo==null)throw new SecurityException("APK has no signing certificate");Set<String> result=new HashSet<>();for(Signature s:p.signingInfo.getApkContentsSigners())result.add(hex(MessageDigest.getInstance("SHA-256").digest(s.toByteArray())));return result;
 }
 void verify(File apk,long expected)throws Exception{
  PackageInfo candidate=activity.getPackageManager().getPackageArchiveInfo(apk.getAbsolutePath(),PackageManager.GET_SIGNING_CERTIFICATES);PackageInfo old=installed();
  if(candidate==null||!old.packageName.equals(candidate.packageName)||candidate.getLongVersionCode()<=old.getLongVersionCode()||(expected>0&&candidate.getLongVersionCode()!=expected))throw new SecurityException("APK package or version does not match");
  if(!signatures(old).equals(signatures(candidate)))throw new SecurityException("Signing key differs. This may be a temporary debug installation; install the official signed build manually once.");
 }
 void download(){
  if(busy.getAsBoolean()){status("Finish the current transfer or benchmark first.");return;}
  Release r=available;if(r==null){check(true);return;}if(!working.compareAndSet(false,true))return;
  status("Downloading "+r.tag+"…");
  new Thread(()->{File tmp=new File(activity.getCacheDir(),"fluxlink-update.part"),dest=apkFile(activity);try{
   String sums=new String(bytes(open(r.hash),8192),StandardCharsets.UTF_8);String expected=null;
   for(String line:sums.split("\\r?\\n")){String[] parts=line.trim().split("\\s+",2);if(parts.length==2&&parts[1].replaceFirst("^\\*","").equals(APK)&&parts[0].matches("[0-9a-fA-F]{64}")){expected=parts[0].toLowerCase(Locale.ROOT);break;}}
   if(expected==null)throw new SecurityException("Missing APK checksum");
   HttpURLConnection c=open(r.apk);MessageDigest digest=MessageDigest.getInstance("SHA-256");long total=0,last=0;
   try{if(c.getResponseCode()!=200)throw new IOException("APK download HTTP "+c.getResponseCode());try(InputStream in=c.getInputStream();FileOutputStream out=new FileOutputStream(tmp)){byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1){total+=n;if(total>r.size||total>MAX_APK)throw new IOException("APK exceeds expected size");out.write(b,0,n);digest.update(b,0,n);if(total-last>=262144){status("Downloading "+(total*100/r.size)+"%");last=total;}}}}finally{c.disconnect();}
   if(total!=r.size||!expected.equals(hex(digest.digest())))throw new SecurityException("APK checksum mismatch");verify(tmp,r.code);
   if(dest.exists()&&!dest.delete())throw new IOException("Cannot replace cached APK");if(!tmp.renameTo(dest))throw new IOException("Cannot save verified APK");
   prefs.edit().putString("verifiedHash",expected).putLong("verifiedCode",r.code).apply();status("Verified "+r.tag+" • ready to install");ui(this::installDownloaded);
  }catch(Exception e){tmp.delete();status("Update blocked: "+e.getMessage());}finally{working.set(false);}},"flux-update-download").start();
 }
 void installDownloaded(){
  if(busy.getAsBoolean()){status("Finish the current transfer or benchmark first.");return;}
  File f=apkFile(activity);try{
   if(!f.isFile()){status("No verified APK downloaded.");return;}
   String hash=prefs.getString("verifiedHash","");long version=prefs.getLong("verifiedCode",-1);
   if(hash.isEmpty()||version<=0)throw new SecurityException("No verified download");
   MessageDigest md=MessageDigest.getInstance("SHA-256");try(InputStream in=new FileInputStream(f)){byte[] buf=new byte[65536];int n;while((n=in.read(buf))!=-1)md.update(buf,0,n);}if(!hash.equals(hex(md.digest())))throw new SecurityException("Cached APK checksum changed");verify(f,version);
   if(!activity.getPackageManager().canRequestPackageInstalls()){
    new AlertDialog.Builder(activity).setTitle("Allow FluxLink to install updates").setMessage("Enable Allow from this source for FluxLink, return to the app, then tap Install downloaded update. Android still asks for confirmation.").setNegativeButton("Cancel",null).setPositiveButton("Open settings",(d,w)->activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+activity.getPackageName())))).show();return;
   }
   Uri uri=Uri.parse("content://"+activity.getPackageName()+".updates/"+APK);Intent intent=new Intent(Intent.ACTION_VIEW);intent.setDataAndType(uri,MIME);intent.setClipData(ClipData.newRawUri("FluxLink APK",uri));intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);activity.startActivity(intent);
  }catch(Exception e){status("Install blocked: "+e.getMessage());}
 }
 public static final class ApkProvider extends ContentProvider {
  @Override public boolean onCreate(){return true;}
  private File file(Uri uri){if(!("/"+APK).equals(uri.getPath()))throw new SecurityException("Unknown file");return apkFile(getContext());}
  @Override public String getType(Uri uri){file(uri);return MIME;}
  @Override public Cursor query(Uri uri,String[] projection,String selection,String[] args,String order){File f=file(uri);String[] cols=projection==null?new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE}:projection;MatrixCursor c=new MatrixCursor(cols);Object[] row=new Object[cols.length];for(int i=0;i<cols.length;i++){if(OpenableColumns.DISPLAY_NAME.equals(cols[i]))row[i]=APK;else if(OpenableColumns.SIZE.equals(cols[i]))row[i]=f.length();}c.addRow(row);return c;}
  @Override public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{if(!"r".equals(mode))throw new SecurityException("Read only");return ParcelFileDescriptor.open(file(uri),ParcelFileDescriptor.MODE_READ_ONLY);}
  @Override public Uri insert(Uri u,ContentValues v){throw new UnsupportedOperationException();}
  @Override public int delete(Uri u,String s,String[] a){throw new UnsupportedOperationException();}
  @Override public int update(Uri u,ContentValues v,String s,String[] a){throw new UnsupportedOperationException();}
 }
}
