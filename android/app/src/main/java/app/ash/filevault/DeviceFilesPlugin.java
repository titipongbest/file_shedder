package app.ash.filevault;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.provider.Settings;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;


@CapacitorPlugin(
    name = "DeviceFiles",
    permissions = {
        @Permission(
            strings = {
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            },
            alias = "storage"
        )
    }
)
public class DeviceFilesPlugin extends Plugin {
    private static final int CHUNK = 256 * 1024;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final SecureRandom random = new SecureRandom();

    @Override
    protected void handleOnResume() {
        notifyListeners("resume", new JSObject());
    }

    @PluginMethod
    public void permission(PluginCall call) {
        call.resolve(status());
    }

    @PluginMethod
    public void requestPermission(PluginCall call) {
        if (Build.VERSION.SDK_INT >= 30) {
            openAllFilesSettings();
            call.resolve(status());
            return;
        }
        if (getPermissionState("storage") == PermissionState.GRANTED) {
            call.resolve(status());
            return;
        }
        requestPermissionForAlias("storage", call, "permDone");
    }

    @PermissionCallback
    private void permDone(PluginCall call) {
        call.resolve(status());
    }

    @PluginMethod
    public void list(PluginCall call) {
        if (!canReadStorage()) {
            call.reject("permission");
            return;
        }
        io.execute(() -> {
            try {
                File dir = resolveAllowed(call.getString("path"));
                if (!dir.exists() || !dir.isDirectory()) {
                    finishReject(call, "ไม่พบโฟลเดอร์");
                    return;
                }
                File[] kids = dir.listFiles();
                if (kids == null) kids = new File[0];
                Arrays.sort(kids, (a, b) -> {
                    if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                    return a.getName().compareToIgnoreCase(b.getName());
                });
                JSArray entries = new JSArray();
                for (File kid : kids) {
                    if (kid.getName().startsWith(".")) continue;
                    JSObject item = new JSObject();
                    item.put("name", kid.getName());
                    item.put("path", kid.getAbsolutePath());
                    item.put("dir", kid.isDirectory());
                    item.put("size", kid.isDirectory() ? 0 : kid.length());
                    item.put("mtime", kid.lastModified());
                    entries.put(item);
                }
                File parent = dir.getParentFile();
                JSObject result = new JSObject();
                result.put("path", dir.getAbsolutePath());
                result.put("name", label(dir));
                result.put("parent", parent == null || isStorageRoot(dir) ? JSONObjectNull() : parent.getAbsolutePath());
                result.put("entries", entries);
                try {
                    StatFs stat = new StatFs(dir.getAbsolutePath());
                    result.put("free", stat.getAvailableBytes());
                    result.put("total", stat.getTotalBytes());
                } catch (Exception ignored) {
                    result.put("free", 0);
                    result.put("total", 0);
                }
                finishResolve(call, result);
            } catch (Exception ex) {
                finishReject(call, ex.getMessage() == null ? "อ่านไฟล์ไม่ได้" : ex.getMessage());
            }
        });
    }

    @PluginMethod
    public void shred(PluginCall call) {
        if (!canReadStorage()) {
            call.reject("permission");
            return;
        }
        JSArray paths = call.getArray("paths");
        if (paths == null || paths.length() == 0) {
            call.reject("ไม่มีไฟล์ที่เลือก");
            return;
        }
        String method = call.getString("method", "dod");
        List<String> selected = new ArrayList<>();
        for (int i = 0; i < paths.length(); i++) {
            Object value = paths.opt(i);
            if (value != null && value != org.json.JSONObject.NULL) selected.add(String.valueOf(value));
        }
        io.execute(() -> {
            try {
                List<File> files = new ArrayList<>();
                List<File> dirs = new ArrayList<>();
                for (String raw : selected) {
                    File target = resolveAllowed(raw);
                    if (!target.exists()) continue;
                    collect(target, files, dirs);
                }
                int total = Math.max(files.size(), 1);
                int index = 0;
                for (File file : files) {
                    index++;
                    shredOne(file, method, index, total);
                }
                for (int i = dirs.size() - 1; i >= 0; i--) {
                    File dir = dirs.get(i);
                    if (dir.exists() && dir.isDirectory()) dir.delete();
                }
                JSObject done = new JSObject();
                done.put("ok", true);
                done.put("count", files.size());
                finishResolve(call, done);
            } catch (Exception ex) {
                finishReject(call, ex.getMessage() == null ? "ลบไม่สำเร็จ" : ex.getMessage());
            }
        });
    }

    private void collect(File file, List<File> files, List<File> dirs) throws IOException {
        resolveAllowed(file.getAbsolutePath());
        if (file.isDirectory()) {
            dirs.add(file);
            File[] kids = file.listFiles();
            if (kids == null) return;
            for (File kid : kids) collect(kid, files, dirs);
            return;
        }
        files.add(file);
    }

    private void shredOne(File file, String method, int index, int total) throws IOException {
        String[] passes = passesFor(method);
        long length = Math.max(file.length(), 0L);
        for (int pass = 0; pass < passes.length; pass++) {
            try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
                if (length > 0) {
                    byte[] buf = new byte[CHUNK];
                    long written = 0;
                    while (written < length) {
                        int n = (int) Math.min(buf.length, length - written);
                        fill(buf, n, passes[pass]);
                        raf.write(buf, 0, n);
                        written += n;
                        if ((written / CHUNK) % 8 == 0 || written >= length) {
                            emit(file.getName(), index, total, pass + 1, passes.length, length == 0 ? 100 : (int) ((written * 100) / length));
                        }
                    }
                }
                FileChannel channel = raf.getChannel();
                channel.force(true);
            }
            emit(file.getName(), index, total, pass + 1, passes.length, 100);
        }
        String original = file.getAbsolutePath();
        File renamed = new File(file.getParentFile(), "." + UUID.randomUUID());
        File victim = file.renameTo(renamed) ? renamed : file;
        if (!victim.delete() && victim.exists()) {
            throw new IOException("ลบ " + file.getName() + " ไม่ได้");
        }
        MediaScannerConnection.scanFile(getContext(), new String[]{original}, null, null);
    }

    private void emit(String name, int index, int total, int pass, int passes, int percent) {
        JSObject data = new JSObject();
        data.put("name", name);
        data.put("index", index);
        data.put("total", total);
        data.put("pass", pass);
        data.put("passes", passes);
        data.put("percent", percent);
        Activity activity = getActivity();
        if (activity == null) {
            notifyListeners("progress", data);
            return;
        }
        activity.runOnUiThread(() -> notifyListeners("progress", data));
    }

    private void fill(byte[] buf, int n, String kind) {
        if ("rnd".equals(kind)) {
            byte[] tmp = new byte[n];
            random.nextBytes(tmp);
            System.arraycopy(tmp, 0, buf, 0, n);
            return;
        }
        byte value = (byte) Integer.parseInt(kind, 16);
        for (int i = 0; i < n; i++) buf[i] = value;
    }

    private String[] passesFor(String method) {
        if ("quick".equals(method)) return new String[]{"rnd"};
        if ("deep".equals(method)) return new String[]{"00", "ff", "rnd", "55", "aa", "rnd", "00"};
        return new String[]{"00", "ff", "rnd"};
    }

    private Object JSONObjectNull() {
        return org.json.JSONObject.NULL;
    }

    private void finishResolve(PluginCall call, JSObject data) {
        Activity activity = getActivity();
        if (activity == null) call.resolve(data);
        else activity.runOnUiThread(() -> call.resolve(data));
    }

    private void finishReject(PluginCall call, String message) {
        Activity activity = getActivity();
        if (activity == null) call.reject(message);
        else activity.runOnUiThread(() -> call.reject(message));
    }

    private JSObject status() {
        JSObject data = new JSObject();
        boolean granted = canReadStorage();
        data.put("granted", granted);
        File root = Environment.getExternalStorageDirectory();
        data.put("root", root == null ? "/storage/emulated/0" : root.getAbsolutePath());
        data.put("sdk", Build.VERSION.SDK_INT);
        JSArray shortcuts = new JSArray();
        if (root != null) {
            putShortcut(shortcuts, "เครื่องนี้", root);
            putShortcut(shortcuts, "ดาวน์โหลด", new File(root, "Download"));
            putShortcut(shortcuts, "รูปภาพ", new File(root, "DCIM"));
            putShortcut(shortcuts, "ภาพ", new File(root, "Pictures"));
            putShortcut(shortcuts, "วิดีโอ", new File(root, "Movies"));
            putShortcut(shortcuts, "เอกสาร", new File(root, "Documents"));
            putShortcut(shortcuts, "เพลง", new File(root, "Music"));
        }
        data.put("shortcuts", shortcuts);
        return data;
    }

    private void putShortcut(JSArray shortcuts, String name, File dir) {
        if (dir == null || !dir.isDirectory()) return;
        JSObject item = new JSObject();
        item.put("name", name);
        item.put("path", dir.getAbsolutePath());
        shortcuts.put(item);
    }

    private boolean canReadStorage() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return getPermissionState("storage") == PermissionState.GRANTED;
    }

    private void openAllFilesSettings() {
        Activity activity = getActivity();
        if (activity == null) return;
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
            intent.setData(Uri.parse("package:" + activity.getPackageName()));
            activity.startActivity(intent);
        } catch (Exception ex) {
            Intent intent = new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
            activity.startActivity(intent);
        }
    }

    private File resolveAllowed(String raw) throws IOException {
        File root = Environment.getExternalStorageDirectory();
        if (raw == null || raw.trim().isEmpty()) raw = root.getAbsolutePath();
        File file = new File(raw).getCanonicalFile();
        String path = file.getPath();
        File canonicalRoot = root.getCanonicalFile();
        String rootPath = canonicalRoot.getPath();
        boolean underRoot = path.equals(rootPath) || path.startsWith(rootPath + File.separator);
        boolean underStorage = path.equals("/storage") || path.startsWith("/storage/") || path.startsWith("/sdcard");
        if (!underRoot && !underStorage) throw new IOException("อยู่นอกพื้นที่เก็บข้อมูล");
        if (path.startsWith("/data") || path.startsWith("/system") || path.startsWith("/proc")) {
            throw new IOException("อยู่นอกพื้นที่เก็บข้อมูล");
        }
        return file;
    }

    private boolean isStorageRoot(File dir) {
        File root = Environment.getExternalStorageDirectory();
        return root != null && dir.getAbsolutePath().equals(root.getAbsolutePath());
    }

    private String label(File dir) {
        if (isStorageRoot(dir)) return "เครื่องนี้";
        return dir.getName();
    }
}
