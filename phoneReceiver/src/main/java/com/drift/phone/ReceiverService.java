package com.drift.phone;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.content.Context;
import android.graphics.*;
import android.net.*;
import android.net.wifi.WifiManager;
import android.os.*;
import android.view.*;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Button;
import java.net.*;
import java.nio.charset.StandardCharsets;

public class ReceiverService extends AccessibilityService {
    public static volatile ReceiverService instance;
    private final Object lock=new Object();
    private final Handler main=new Handler(Looper.getMainLooper());
    private volatile DatagramSocket socket;
    private volatile String status="Готов к запуску";
    private volatile boolean listening;
    private Network wifi;
    private WifiManager.MulticastLock multicast;
    private Peer pending, active;
    private long openedAt,lastPacket,approvedAt,lastAction;
    private int dx,dy,scroll,action;
    private boolean center;
    private int generation;
    private WindowManager wm;
    private CursorView cursor;
    private Button stopButton;
    private float x,y;
    private boolean gestureBusy;
    private static final long IDLE=60_000, MAX=15*60_000;
    private static class Peer {
        final InetAddress ip; final int port; final String id,name;
        Peer(DatagramPacket p,String id,String name){this.ip=p.getAddress();this.port=p.getPort();this.id=id;this.name=name;}
        boolean same(DatagramPacket p){return ip.equals(p.getAddress()) && port==p.getPort();}
    }
    @Override public void onServiceConnected(){
        instance=this;
        wm=getSystemService(WindowManager.class);
        status="Готов к запуску";
        main.post(tick);
    }
    public boolean isListening(){return listening;}
    public String getStatus(){return status;}
    public boolean hasRequest(){synchronized(lock){return pending!=null && active==null;}}
    private boolean unlocked(){
        return getSystemService(PowerManager.class).isInteractive() && !getSystemService(KeyguardManager.class).isKeyguardLocked();
    }
    public void startSession(){
        if(listening || !unlocked())return;
        ConnectivityManager cm=getSystemService(ConnectivityManager.class);
        Network found=null;
        for(Network n:cm.getAllNetworks()){
            NetworkCapabilities c=cm.getNetworkCapabilities(n);
            if(c!=null && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)){found=n;break;}
        }
        if(found==null){status="Подключите телефон к Wi-Fi";return;}
        wifi=found;
        try{
            DatagramSocket s=new DatagramSocket(null);
            socket=s;
            s.setReuseAddress(false);
            s.bind(new InetSocketAddress(47800));
            wifi.bindSocket(s);
            s.setSoTimeout(1000);
            WifiManager manager=getApplicationContext().getSystemService(WifiManager.class);
            multicast=manager.createMulticastLock("drift-phone");
            multicast.setReferenceCounted(false);multicast.acquire();
            synchronized(lock){
                generation++;listening=true;openedAt=SystemClock.elapsedRealtime();
                pending=null;active=null;dx=dy=scroll=action=0;center=false;
                status="Поиск: выберите Drift Phone на часах";
            }
            final int run=generation;
            final Network network=wifi;
            new Thread(()->receive(s,network,run),"Drift local receiver").start();
        }catch(Exception e){stopSession("Не удалось открыть Wi-Fi: "+e.getClass().getSimpleName());}
    }
    private void receive(DatagramSocket s,Network network,int run){
        byte[] buf=new byte[512];
        try{
            while(!s.isClosed()){
                DatagramPacket p=new DatagramPacket(buf,buf.length);
                try{s.receive(p);}catch(SocketTimeoutException e){continue;}
                if(!isLocal(network,p.getAddress()))continue;
                String msg=new String(p.getData(),p.getOffset(),p.getLength(),StandardCharsets.UTF_8).trim();
                synchronized(lock){
                    if(!listening || run!=generation || !unlocked())continue;
                    handle(s,p,msg,run);
                }
            }
        }catch(Exception e){
            main.post(()->{if(run==generation && listening)stopSession("Связь потеряна");});
        }
    }
    private boolean isLocal(Network network,InetAddress address){
        if(!(address instanceof Inet4Address)||address.isLoopbackAddress())return false;
        try{
            LinkProperties props=getSystemService(ConnectivityManager.class).getLinkProperties(network);
            if(props==null)return false;
            for(LinkAddress la:props.getLinkAddresses()){
                if(!(la.getAddress() instanceof Inet4Address))continue;
                byte[] a=la.getAddress().getAddress(),b=address.getAddress();
                int remaining=la.getPrefixLength();boolean same=remaining>0;
                for(int i=0;i<4 && same && remaining>0;i++){
                    int bits=Math.min(8,remaining), mask=(0xff<<(8-bits))&0xff;
                    if((a[i]&mask)!=(b[i]&mask))same=false;
                    remaining-=bits;
                }
                if(same)return true;
            }
        }catch(Exception ignored){}
        return false;
    }
    private void reply(DatagramSocket s,DatagramPacket p,String message){
        try{
            byte[] data=message.getBytes(StandardCharsets.UTF_8);
            s.send(new DatagramPacket(data,data.length,p.getAddress(),p.getPort()));
        }catch(Exception ignored){}
    }
    private void handle(DatagramSocket s,DatagramPacket p,String msg,int run){
        long now=SystemClock.elapsedRealtime();
        if(msg.startsWith("DRIFT?")){
            if(active==null)reply(s,p,"DRIFT! Drift Phone");
            return;
        }
        if(msg.startsWith("HELLO ")){
            String[] parts=msg.split(" ",3);
            if(parts.length<3 || parts[1].length()>128)return;
            if(active!=null){
                if(active.same(p)&&active.id.equals(parts[1])){
                    lastPacket=now;reply(s,p,"OK");
                }else reply(s,p,"NO");
                return;
            }
            if(pending==null){
                String name=parts[2].replaceAll("[\\p{Cntrl}]","").trim();
                pending=new Peer(p,parts[1],name.substring(0,Math.min(name.length(),80)));
                status="Запрос: "+pending.name+"\nIP: "+pending.ip.getHostAddress()+"\nРазрешите только свои часы.";
            }
            if(pending.same(p)&&pending.id.equals(parts[1]))reply(s,p,"WAIT");else reply(s,p,"NO");
            return;
        }
        if(active==null||!active.same(p))return;
        if(msg.equals("BYE")){
            main.post(()->{if(run==generation)stopSession("Часы отключились");});return;
        }
        if(msg.startsWith("m ")){
            String[] a=msg.split(" ");
            if(a.length==3)try{
                dx=clamp(dx+clamp(Integer.parseInt(a[1]),-250,250),-1200,1200);
                dy=clamp(dy+clamp(Integer.parseInt(a[2]),-250,250),-1200,1200);
                lastPacket=now;
            }catch(NumberFormatException ignored){}
            return;
        }
        if(msg.equals("center")){center=true;lastPacket=now;return;}
        if(now-lastAction<160)return;
        if(msg.equals("click")||msg.equals("double")){
            action=msg.equals("double")?2:1;lastAction=lastPacket=now;
        }else if(msg.startsWith("s ")){
            try{scroll=clamp(Integer.parseInt(msg.substring(2)),-3,3);lastAction=lastPacket=now;}
            catch(NumberFormatException ignored){}
        }
    }
    private static int clamp(int n,int min,int max){return Math.max(min,Math.min(max,n));}
    public void approve(){
        synchronized(lock){
            if(!listening||pending==null||!unlocked())return;
            active=pending;pending=null;approvedAt=lastPacket=SystemClock.elapsedRealtime();center=true;
            status="Подключено: "+active.name+"\nНажмите «Стоп» для отключения.";
        }
        showOverlay();
    }
    public void reject(){stopSession("Запрос отклонён");}
    public void stopSession(String reason){
        synchronized(lock){
            generation++;listening=false;pending=active=null;dx=dy=scroll=action=0;center=false;
            DatagramSocket s=socket;socket=null;if(s!=null)s.close();
            status=reason;
        }
        if(multicast!=null){try{if(multicast.isHeld())multicast.release();}catch(Exception ignored){}multicast=null;}
        removeOverlay();
    }
    private void showOverlay(){
        if(cursor!=null)return;
        try{
            cursor=new CursorView(this);
            WindowManager.LayoutParams p=new WindowManager.LayoutParams(-1,-1,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE|WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
            p.gravity=Gravity.TOP|Gravity.LEFT;
            wm.addView(cursor,p);
            stopButton=new Button(this);
            stopButton.setText("■ Стоп Drift");stopButton.setAllCaps(false);
            stopButton.setTextColor(Color.WHITE);stopButton.setBackgroundColor(0xff9b2635);
            stopButton.setOnClickListener(v->stopSession("Остановлено"));
            WindowManager.LayoutParams q=new WindowManager.LayoutParams(-2,-2,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,PixelFormat.TRANSLUCENT);
            q.gravity=Gravity.TOP|Gravity.RIGHT;
            q.y=(int)(36*getResources().getDisplayMetrics().density);
            wm.addView(stopButton,q);
        }catch(Exception e){stopSession("Ошибка отображения курсора");}
    }
    private void removeOverlay(){
        if(cursor!=null){try{wm.removeViewImmediate(cursor);}catch(Exception ignored){}cursor=null;}
        if(stopButton!=null){try{wm.removeViewImmediate(stopButton);}catch(Exception ignored){}stopButton=null;}
    }
    private final Runnable tick=new Runnable(){
        public void run(){
            try{
                if(listening){
                    if(!unlocked()){stopSession("Отключено: экран заблокирован");}
                    else{
                        int mx,my,a,s;boolean c,connected,expired;
                        long now=SystemClock.elapsedRealtime();
                        synchronized(lock){
                            connected=active!=null;
                            expired=connected ? (now-approvedAt>MAX||now-lastPacket>IDLE) : now-openedAt>120000;
                            mx=dx;my=dy;a=action;s=scroll;c=center;
                            dx=dy=action=scroll=0;center=false;
                        }
                        if(expired)stopSession("Сеанс завершён по таймеру");
                        else if(connected && cursor!=null && cursor.getWidth()>1 && cursor.getHeight()>1){
                            if(c){x=cursor.getWidth()/2f;y=cursor.getHeight()/2f;}
                            x=Math.max(0,Math.min(cursor.getWidth()-1,x+mx));
                            y=Math.max(0,Math.min(cursor.getHeight()-1,y+my));
                            cursor.invalidate();
                            if(a!=0)tap(a);
                            else if(s!=0)swipe(s);
                        }
                    }
                }
            }finally{main.postDelayed(this,listening?16:250);}
        }
    };
    private void tap(int count){
        if(gestureBusy||cursor==null||!unlocked())return;
        int[] loc=new int[2];cursor.getLocationOnScreen(loc);
        Path path=new Path();path.moveTo(x+loc[0],y+loc[1]);
        GestureDescription.Builder builder=new GestureDescription.Builder();
        builder.addStroke(new GestureDescription.StrokeDescription(path,0,45));
        if(count==2)builder.addStroke(new GestureDescription.StrokeDescription(path,110,45));
        perform(builder.build());
    }
    private void swipe(int steps){
        if(gestureBusy||cursor==null||!unlocked())return;
        int[] loc=new int[2];cursor.getLocationOnScreen(loc);
        float h=cursor.getHeight();
        float from=Math.max(h*.2f,Math.min(h*.8f,y));
        float to=Math.max(h*.08f,Math.min(h*.92f,from-steps*h*.13f));
        Path path=new Path();path.moveTo(loc[0]+x,loc[1]+from);path.lineTo(loc[0]+x,loc[1]+to);
        perform(new GestureDescription.Builder().addStroke(new GestureDescription.StrokeDescription(path,0,150)).build());
    }
    private void perform(GestureDescription g){
        gestureBusy=true;
        boolean accepted=dispatchGesture(g,new GestureResultCallback(){
            @Override public void onCompleted(GestureDescription ignored){gestureBusy=false;}
            @Override public void onCancelled(GestureDescription ignored){gestureBusy=false;}
        },main);
        if(!accepted)gestureBusy=false;
    }
    private class CursorView extends View{
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        CursorView(Context ctx){super(ctx);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);}
        @Override protected void onSizeChanged(int w,int h,int ow,int oh){if(ow==0){x=w/2f;y=h/2f;}}
        @Override protected void onDraw(Canvas canvas){
            float d=getResources().getDisplayMetrics().density;
            canvas.save();canvas.translate(x,y);
            Path p=new Path();p.moveTo(0,0);p.lineTo(0,24*d);p.lineTo(6*d,18*d);p.lineTo(12*d,27*d);p.lineTo(16*d,24*d);p.lineTo(10*d,15*d);p.lineTo(20*d,15*d);p.close();
            paint.setStyle(Paint.Style.FILL);paint.setColor(0xffe6f4ff);canvas.drawPath(p,paint);
            paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(1.7f*d);paint.setColor(0xff101728);canvas.drawPath(p,paint);
            canvas.restore();
        }
    }
    @Override public void onAccessibilityEvent(AccessibilityEvent event){}
    @Override public void onInterrupt(){stopSession("Сервис остановлен");}
    @Override public void onDestroy(){main.removeCallbacks(tick);stopSession("Сервис отключён");instance=null;super.onDestroy();}
}