package com.drift.phone;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public class MainActivity extends Activity {
    private static final String LOCAL = "android.permission.ACCESS_LOCAL_NETWORK";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView status;
    private Button start, allow, deny, stop;
    private final Runnable refresh = new Runnable() {
        public void run() { update(); handler.postDelayed(this, 250); }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = (int)(24 * getResources().getDisplayMetrics().density);
        root.setPadding(p,p,p,p);
        root.setOnApplyWindowInsetsListener((v,insets)-> {
            android.graphics.Insets bars=insets.getInsets(android.view.WindowInsets.Type.systemBars());
            v.setPadding(p+bars.left,p+bars.top,p+bars.right,p+bars.bottom);
            return insets;
        });
        scroll.addView(root);
        setContentView(scroll);
        TextView title = new TextView(this);
        title.setText("Drift Phone");
        title.setTextSize(32);
        title.setTextColor(Color.WHITE);
        root.addView(title);
        TextView guide = new TextView(this);
        guide.setText("Подключите телефон и часы к одной доверенной Wi-Fi сети. Разрешите специальные возможности, запустите приёмник и выберите Drift Phone на часах. Подтвердите запрос только от своих часов.\n\nКурсор и касания работают лишь во время активного сеанса. Для отключения нажмите «Стоп» на экране.");
        guide.setTextSize(16);
        root.addView(guide);
        button(root,"Специальные возможности", v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        start = button(root,"Запустить поиск часов", v -> begin());
        status = new TextView(this);
        status.setTextSize(19);
        status.setPadding(0,p/2,0,p/2);
        root.addView(status);
        allow = button(root,"Разрешить подключение", v -> { ReceiverService s=ReceiverService.instance; if(s!=null) s.approve(); update(); });
        deny = button(root,"Отклонить", v -> { ReceiverService s=ReceiverService.instance; if(s!=null) s.reject(); update(); });
        stop = button(root,"Остановить", v -> { ReceiverService s=ReceiverService.instance; if(s!=null) s.stopSession("Остановлено"); update(); });
        update();
    }
    private Button button(LinearLayout parent,String text,View.OnClickListener action) {
        Button b=new Button(this); b.setText(text); b.setAllCaps(false); b.setOnClickListener(action); parent.addView(b); return b;
    }
    private void begin() {
        if (Build.VERSION.SDK_INT >= 37 && checkSelfPermission(LOCAL) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{LOCAL}, 1); return;
        }
        ReceiverService s=ReceiverService.instance; if(s!=null) s.startSession(); update();
    }
    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] results) {
        super.onRequestPermissionsResult(code,permissions,results);
        if(code==1 && results.length>0 && results[0]==PackageManager.PERMISSION_GRANTED) begin();
        else if(code==1) status.setText("Нет разрешения на локальную сеть");
    }
    private void update() {
        ReceiverService s=ReceiverService.instance;
        if(s==null) {
            status.setText("Сначала включите Drift Phone в специальных возможностях.");
            start.setEnabled(false); stop.setEnabled(false); allow.setVisibility(View.GONE); deny.setVisibility(View.GONE); return;
        }
        status.setText(s.getStatus()); start.setEnabled(!s.isListening()); stop.setEnabled(s.isListening());
        boolean pending=s.hasRequest();
        allow.setVisibility(pending?View.VISIBLE:View.GONE); deny.setVisibility(pending?View.VISIBLE:View.GONE);
    }
    @Override protected void onResume(){super.onResume();handler.post(refresh);}
    @Override protected void onPause(){handler.removeCallbacks(refresh);super.onPause();}
}
