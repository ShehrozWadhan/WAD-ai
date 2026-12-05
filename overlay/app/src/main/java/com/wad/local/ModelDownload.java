package com.wad.local;

import android.content.Context;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.regex.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.HttpsURLConnection;

public final class ModelDownload {
    public static final String URL = "https://huggingface.co/Qwen/Qwen3-0.6B-GGUF/resolve/main/Qwen3-0.6B-Q8_0.gguf";
    public static final String NAME = "Qwen3-0.6B-Q8_0.gguf";
    public static final long SIZE = 639446688L;
    public static final String SHA = "9465e63a22add5354d9bb4b99e90117043c7124007664907259bd16d043bb031";
    public final File file, part;
    final android.content.SharedPreferences prefs;
    public volatile long downloaded;
    public volatile String status = "Ready";
    public volatile boolean running;
    final AtomicBoolean paused = new AtomicBoolean();
    private volatile HttpsURLConnection active;
    public ModelDownload(Context c) {
        prefs=c.getSharedPreferences("wad_private",Context.MODE_PRIVATE);
        File dir = new File(c.getFilesDir(), "model"); dir.mkdirs();
        file = new File(dir, NAME); part = new File(dir, NAME + ".part"); downloaded = part.length();
    }
    public boolean ready() { return file.isFile() && file.length() == SIZE; }
    public synchronized void start() {
        if (running || ready()) return;
        paused.set(false); running = true; status = "Connecting securely";
        new Thread(this::run, "wad-model-download").start();
    }
    public void pause() { paused.set(true); status = "Pausing"; }
    private HttpsURLConnection connect(long offset) throws IOException {
        URL u = new URL(URL);
        for (int i=0;i<10;i++) {
            if (paused.get()) throw new InterruptedIOException();
            if (!"https".equalsIgnoreCase(u.getProtocol())) throw new IOException("Non-HTTPS redirect blocked");
            HttpsURLConnection c = (HttpsURLConnection)u.openConnection(); active=c;
            c.setInstanceFollowRedirects(false); c.setConnectTimeout(20000); c.setReadTimeout(20000);
            c.setRequestProperty("Accept-Encoding", "identity");
            if (offset>0) c.setRequestProperty("Range", "bytes="+offset+"-");
            int code = c.getResponseCode();
            if (code==301 || code==302 || code==303 || code==307 || code==308) {
                String loc = c.getHeaderField("Location"); c.disconnect();
                if (loc==null) throw new IOException("Missing redirect destination");
                u = new URL(u,loc); continue;
            }
            return c;
        }
        throw new IOException("Too many redirects");
    }
    private void run() {
        try {
            if (file.exists() && !ready() && !file.delete()) throw new IOException("Cannot remove invalid model");
            if (part.length()>SIZE && !part.delete()) throw new IOException("Cannot remove invalid partial file");
            long offset=part.length(); downloaded=offset;
            if (offset<SIZE) {
                if (part.getParentFile().getUsableSpace() < SIZE-offset+32L*1024*1024) throw new IOException("Free at least 750 MB of storage, then retry");
                HttpsURLConnection c=connect(offset);
                try {
                    int code=c.getResponseCode();
                    if (code==206) {
                        String range=c.getHeaderField("Content-Range");
                        Matcher m=Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)").matcher(range==null?"":range);
                        if(!m.matches() || Long.parseLong(m.group(1))!=offset || Long.parseLong(m.group(2))!=SIZE-1 || Long.parseLong(m.group(3))!=SIZE) throw new IOException("Unexpected model range or size");
                    } else if(code==200) {
                        // Some mirrors ignore Range. Restart rather than append a full response.
                        offset=0; downloaded=0;
                        long len=c.getContentLengthLong();
                        if(len>=0 && len!=SIZE) throw new IOException("Model size changed; update WAD before downloading");
                    } else throw new IOException("Download HTTP "+code);
                    status="Downloading model";
                    try (InputStream in=new BufferedInputStream(c.getInputStream()); FileOutputStream out=new FileOutputStream(part,offset>0)) {
                        byte[] buf=new byte[128*1024]; int n;
                        while(!paused.get() && (n=in.read(buf))!=-1) {
                            if(downloaded+n>SIZE) throw new IOException("Model exceeds expected size");
                            out.write(buf,0,n); downloaded+=n;
                        }
                        out.getFD().sync();
                    }
                } finally { c.disconnect(); active=null; }
            }
            if(paused.get()) { status="Paused · progress saved"; return; }
            if(part.length()!=SIZE) throw new IOException("Connection interrupted; retry to resume");
            status="Verifying SHA-256";
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            try(InputStream in=new BufferedInputStream(new FileInputStream(part))) {
                byte[] b=new byte[256*1024]; int n;
                while(!paused.get() && (n=in.read(b))!=-1) digest.update(b,0,n);
            }
            if(paused.get()) { status="Paused · progress saved"; return; }
            StringBuilder hash=new StringBuilder(); for(byte b:digest.digest()) hash.append(String.format(Locale.ROOT,"%02x",b&255));
            if(!SHA.contentEquals(hash)) { if(!part.delete()) throw new IOException("Invalid checksum; clear app storage"); downloaded=0; throw new IOException("Checksum mismatch; retry the download"); }
            if(!part.renameTo(file)) throw new IOException("Cannot finalize model file");
            prefs.edit().putBoolean("setup_complete",true).apply();
            status="Ready"; downloaded=SIZE;
        } catch(Exception e) {
            downloaded=part.length(); status=paused.get()?"Paused · progress saved": "Download interrupted · "+(e.getMessage()==null?"Retry to resume":e.getMessage());
        } finally { HttpsURLConnection c=active; if(c!=null)c.disconnect(); active=null; running=false; }
    }
}
