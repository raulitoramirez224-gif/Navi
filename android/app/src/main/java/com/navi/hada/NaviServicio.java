package com.navi.hada;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.view.KeyEvent;

/**
 * Modo manos libres: mantiene a Navi despierta con la pantalla apagada o mientras
 * usas otras apps (servicio en primer plano de tipo micrófono, obligatorio en Android 14),
 * y recibe el botón de los audífonos.
 */
public class NaviServicio extends Service {

    /** Lo que el servicio le avisa a la pantalla de Navi. */
    interface Aviso { void boton(); void detenido(); }
    static volatile Aviso aviso;
    static volatile boolean activo = false;

    private static final String CANAL = "navi-manos-libres";
    private static final String DETENER = "com.navi.hada.DETENER";

    private MediaSession sesion;
    private PowerManager.WakeLock despierta;

    static void iniciar(Context c) {
        c.startForegroundService(new Intent(c, NaviServicio.class));
    }

    static void detener(Context c) {
        c.stopService(new Intent(c, NaviServicio.class));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && DETENER.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (activo) return START_NOT_STICKY;

        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CANAL, "Navi manos libres", NotificationManager.IMPORTANCE_LOW));
        PendingIntent abrir = PendingIntent.getActivity(this, 0,
            new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE);
        PendingIntent parar = PendingIntent.getService(this, 1,
            new Intent(this, NaviServicio.class).setAction(DETENER), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CANAL)
            .setSmallIcon(R.drawable.ic_notificacion)
            .setContentTitle("Navi te escucha")
            .setContentText("Di \"Navi\" o presiona el botón de tus audífonos.")
            .setContentIntent(abrir)
            .setOngoing(true)
            .addAction(new Notification.Action.Builder(null, "Detener", parar).build())
            .build();
        try {
            if (Build.VERSION.SDK_INT >= 30) startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            else startForeground(7, n);
        } catch (Exception e) {
            // Android no dejó usar el micrófono en segundo plano (p. ej. sin permiso).
            stopSelf();
            return START_NOT_STICKY;
        }
        activo = true;

        // Que el procesador no se duerma mientras Navi piensa con la pantalla apagada.
        PowerManager pm = getSystemService(PowerManager.class);
        despierta = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "navi:manos-libres");
        despierta.acquire(4 * 60 * 60 * 1000L);

        prepararBotonAudifonos();
        return START_NOT_STICKY;
    }

    /** El botón de los audífonos le llega a la última app que sonó: tocamos un instante de silencio. */
    private void prepararBotonAudifonos() {
        sesion = new MediaSession(this, "Navi");
        sesion.setCallback(new MediaSession.Callback() {
            @Override public boolean onMediaButtonEvent(Intent i) {
                KeyEvent k = i.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                if (k == null || k.getAction() != KeyEvent.ACTION_DOWN || k.getRepeatCount() > 0) return true;
                switch (k.getKeyCode()) {
                    case KeyEvent.KEYCODE_HEADSETHOOK:
                    case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                    case KeyEvent.KEYCODE_MEDIA_PLAY:
                    case KeyEvent.KEYCODE_MEDIA_PAUSE:
                        Aviso a = aviso;
                        if (a != null) a.boton();
                        return true;
                }
                return super.onMediaButtonEvent(i);
            }
        });
        sesion.setPlaybackState(new PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE)
            .setState(PlaybackState.STATE_PLAYING, 0, 1f)
            .build());
        sesion.setActive(true);
        new Thread(() -> {
            try {
                int frec = 16000, bytes = frec / 5 * 2; // 0.2 s de silencio
                AudioTrack t = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(frec)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(bytes)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build();
                t.write(new byte[bytes], 0, bytes);
                t.play();
                Thread.sleep(300);
                t.release();
            } catch (Exception ignored) {}
        }).start();
    }

    @Override
    public void onDestroy() {
        activo = false;
        if (sesion != null) { sesion.setActive(false); sesion.release(); sesion = null; }
        if (despierta != null && despierta.isHeld()) despierta.release();
        Aviso a = aviso;
        if (a != null) a.detenido();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
