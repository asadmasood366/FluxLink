package com.fluxlink.diagnostic;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.*;
import android.media.Image;
import android.media.ImageReader;
import android.graphics.ImageFormat;
import android.os.*;
import android.util.Size;
import android.view.*;
import android.widget.*;
import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class QrScannerActivity extends Activity {
 static final String RESULT="flux_qr";
 private TextureView preview;
 private TextView status;
 private HandlerThread thread;
 private Handler cameraHandler;
 private CameraDevice camera;
 private CameraCaptureSession session;
 private ImageReader reader;
 private Surface surface;
 private volatile boolean active=false;
 private final AtomicBoolean opening=new AtomicBoolean(),finished=new AtomicBoolean();
 private long lastFrame;
 private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
 @Override public void onCreate(Bundle state){
  super.onCreate(state);getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
  LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(0xff0b111b);root.setPadding(dp(16),dp(16),dp(16),dp(16));
  if(Build.VERSION.SDK_INT>=30)root.setOnApplyWindowInsetsListener((v,i)->{android.graphics.Insets x=i.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());v.setPadding(x.left+dp(16),x.top+dp(16),x.right+dp(16),x.bottom+dp(16));return i;});
  TextView title=new TextView(this);title.setText("Scan receiver QR");title.setTextColor(Color.WHITE);title.setTextSize(24);root.addView(title);
  status=new TextView(this);status.setText("Point the rear camera at the other device's QR code.");status.setTextColor(0xff9baec4);status.setPadding(0,dp(12),0,dp(12));root.addView(status);
  preview=new TextureView(this);root.addView(preview,new LinearLayout.LayoutParams(-1,0,1));
  Button close=new Button(this);close.setText("Cancel / return to Send");close.setAllCaps(false);close.setOnClickListener(v->finish());root.addView(close);
  setContentView(root);root.requestApplyInsets();
  preview.setSurfaceTextureListener(new TextureView.SurfaceTextureListener(){
   public void onSurfaceTextureAvailable(SurfaceTexture t,int w,int h){open();}
   public void onSurfaceTextureSizeChanged(SurfaceTexture t,int w,int h){}
   public boolean onSurfaceTextureDestroyed(SurfaceTexture t){return true;}
   public void onSurfaceTextureUpdated(SurfaceTexture t){}
  });
 }
 @Override protected void onResume(){super.onResume();active=true;finished.set(false);thread=new HandlerThread("flux-qr-camera");thread.start();cameraHandler=new Handler(thread.getLooper());if(preview.isAvailable())open();}
 @Override protected void onPause(){active=false;closeCamera();HandlerThread old=thread;thread=null;cameraHandler=null;if(old!=null)old.quitSafely();super.onPause();}
 private void error(String message){runOnUiThread(()->{if(active&&!isFinishing())status.setText(message+" Return to Send and use nearby pairing or QR image.");});}
 private Size choose(Size[] sizes,int targetW,int targetH){if(sizes==null||sizes.length==0)throw new IllegalStateException("No camera output sizes");Size best=sizes[0];double score=Double.MAX_VALUE;for(Size s:sizes){double value=Math.abs(s.getWidth()-targetW)+Math.abs(s.getHeight()-targetH)+Math.abs((double)s.getWidth()/s.getHeight()-(double)targetW/targetH)*500;if(value<score){score=value;best=s;}}return best;}
 private void open(){
  if(!active||cameraHandler==null||!preview.isAvailable()||!opening.compareAndSet(false,true))return;
  if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED){opening.set(false);error("Camera permission is not granted.");return;}
  try{
   CameraManager m=(CameraManager)getSystemService(CAMERA_SERVICE);String selected=null;
   for(String id:m.getCameraIdList()){CameraCharacteristics c=m.getCameraCharacteristics(id);Integer face=c.get(CameraCharacteristics.LENS_FACING);if(face!=null&&face==CameraCharacteristics.LENS_FACING_BACK){selected=id;break;}if(selected==null)selected=id;}
   if(selected==null)throw new IllegalStateException("No camera found");
   CameraCharacteristics c=m.getCameraCharacteristics(selected);
   android.hardware.camera2.params.StreamConfigurationMap map=c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
   if(map==null)throw new IllegalStateException("Camera does not provide output formats");
   Size yuv=choose(map.getOutputSizes(ImageFormat.YUV_420_888),1280,720),display=choose(map.getOutputSizes(SurfaceTexture.class),1280,720);
   SurfaceTexture texture=preview.getSurfaceTexture();if(texture==null)throw new IllegalStateException("Preview unavailable");texture.setDefaultBufferSize(display.getWidth(),display.getHeight());surface=new Surface(texture);
   Integer sensor=c.get(CameraCharacteristics.SENSOR_ORIENTATION);Integer lens=c.get(CameraCharacteristics.LENS_FACING);
   int degrees=getWindowManager().getDefaultDisplay().getRotation()*90;int rotation=(sensor==null?90:sensor)-degrees;rotation=(rotation+360)%360;
   android.graphics.Matrix transform=new android.graphics.Matrix();float cx=preview.getWidth()/2f,cy=preview.getHeight()/2f;transform.postRotate(rotation,cx,cy);if(rotation==90||rotation==270){float sx=preview.getHeight()/(float)Math.max(1,preview.getWidth()),sy=preview.getWidth()/(float)Math.max(1,preview.getHeight());transform.postScale(sx,sy,cx,cy);}preview.setTransform(transform);
   reader=ImageReader.newInstance(yuv.getWidth(),yuv.getHeight(),ImageFormat.YUV_420_888,2);
   reader.setOnImageAvailableListener(this::decode,cameraHandler);
   Handler h=cameraHandler;
   m.openCamera(selected,new CameraDevice.StateCallback(){
    @Override public void onOpened(CameraDevice d){if(!active||h!=cameraHandler){d.close();return;}camera=d;configure(d,h,c);}
    @Override public void onDisconnected(CameraDevice d){d.close();opening.set(false);error("Camera disconnected.");}
    @Override public void onError(CameraDevice d,int code){d.close();opening.set(false);error("Camera unavailable ("+code+").");}
   },h);
  }catch(Exception e){opening.set(false);error("Cannot open camera: "+e.getMessage());}
 }
 private void configure(CameraDevice d,Handler h,CameraCharacteristics chars){
  try{
   if(!active||reader==null||surface==null)return;
   Surface data=reader.getSurface();Surface display=surface;
   d.createCaptureSession(Arrays.asList(display,data),new CameraCaptureSession.StateCallback(){
    @Override public void onConfigured(CameraCaptureSession s){
     if(!active||h!=cameraHandler){s.close();return;}session=s;
     try{CaptureRequest.Builder b=d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);b.addTarget(display);b.addTarget(data);
      int[] modes=chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);if(modes!=null)for(int mode:modes)if(mode==CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE){b.set(CaptureRequest.CONTROL_AF_MODE,mode);break;}
      s.setRepeatingRequest(b.build(),null,h);
     }catch(Exception e){error("Camera preview failed: "+e.getMessage());}
    }
    @Override public void onConfigureFailed(CameraCaptureSession s){s.close();error("Camera preview could not start.");}
   },h);
  }catch(Exception e){error("Camera setup failed: "+e.getMessage());}
 }
 private void decode(ImageReader source){
  try(Image image=source.acquireLatestImage()){
   if(image==null||!active||finished.get())return;long now=SystemClock.elapsedRealtime();if(now-lastFrame<130)return;lastFrame=now;
   int w=image.getWidth(),h=image.getHeight();Image.Plane plane=image.getPlanes()[0];ByteBuffer buf=plane.getBuffer();int row=plane.getRowStride(),pixel=plane.getPixelStride();byte[] luminance=new byte[w*h];int base=buf.position();
   for(int y=0;y<h;y++){int offset=base+y*row;if(pixel==1){buf.position(offset);buf.get(luminance,y*w,w);}else for(int x=0;x<w;x++)luminance[y*w+x]=buf.get(offset+x*pixel);}
   PlanarYUVLuminanceSource lum=new PlanarYUVLuminanceSource(luminance,w,h,0,0,w,h,false);
   Map<DecodeHintType,Object> hints=new EnumMap<>(DecodeHintType.class);hints.put(DecodeHintType.POSSIBLE_FORMATS,Collections.singletonList(BarcodeFormat.QR_CODE));hints.put(DecodeHintType.TRY_HARDER,Boolean.TRUE);
   Result result=new MultiFormatReader().decode(new BinaryBitmap(new HybridBinarizer(lum)),hints);
   String raw=result.getText();if(raw!=null&&raw.startsWith("FLUX4|")&&finished.compareAndSet(false,true))runOnUiThread(()->{if(!isFinishing()){setResult(RESULT_OK,new Intent().putExtra(RESULT,raw));finish();}});
  }catch(NotFoundException ignored){}catch(Exception ignored){}
 }
 private synchronized void closeCamera(){opening.set(false);if(session!=null){try{session.close();}catch(Exception ignored){}session=null;}if(camera!=null){try{camera.close();}catch(Exception ignored){}camera=null;}if(reader!=null){try{reader.close();}catch(Exception ignored){}reader=null;}if(surface!=null){try{surface.release();}catch(Exception ignored){}surface=null;}}
}
