package app.ash.filevault;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;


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
    private final AtomicBoolean wipeCancel = new AtomicBoolean(false);
    private final AtomicBoolean wiping = new AtomicBoolean(false);
    private final BroadcastReceiver mountReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            notifyListeners("volumes", new JSObject());
        }
    };
    private StorageManager.StorageVolumeCallback volumeCallback;

    @Override
    public void load() {
        super.load();
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_MEDIA_MOUNTED);
        filter.addAction(Intent.ACTION_MEDIA_UNMOUNTED);
        filter.addAction(Intent.ACTION_MEDIA_EJECT);
        filter.addAction(Intent.ACTION_MEDIA_REMOVED);
        filter.addDataScheme("file");
        if (Build.VERSION.SDK_INT >= 33) {
            getContext().registerReceiver(mountReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            getContext().registerReceiver(mountReceiver, filter);
        }
        if (Build.VERSION.SDK_INT >= 30) {
            StorageManager manager = (StorageManager) getContext().getSystemService(Context.STORAGE_SERVICE);
            if (manager != null) {
                volumeCallback = new StorageManager.StorageVolumeCallback() {
                    @Override
                    public void onStateChanged(StorageVolume volume) {
                        notifyListeners("volumes", new JSObject());
                    }
                };
                manager.registerStorageVolumeCallback(getContext().getMainExecutor(), volumeCallback);
            }
        }
    }

    @Override
    protected void handleOnDestroy() {
        try {
            getContext().unregisterReceiver(mountReceiver);
        } catch (Exception ignored) {
        }
        if (Build.VERSION.SDK_INT >= 30 && volumeCallback != null) {
            StorageManager manager = (StorageManager) getContext().getSystemService(Context.STORAGE_SERVICE);
            if (manager != null) manager.unregisterStorageVolumeCallback(volumeCallback);
        }
        super.handleOnDestroy();
    }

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
                if (isStorageRoot(dir)) {
                    for (Volume volume : discoverVolumes()) {
                        if (!volume.removable) continue;
                        entries.put(volumeEntry(volume));
                    }
                }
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
                String parentPath = null;
                if (isStorageRoot(dir)) parentPath = null;
                else if (isVolumeRoot(dir)) parentPath = primaryRoot().getAbsolutePath();
                else if (parent != null) parentPath = parent.getAbsolutePath();
                JSObject result = new JSObject();
                result.put("path", dir.getAbsolutePath());
                result.put("name", label(dir));
                result.put("parent", parentPath == null ? JSONObjectNull() : parentPath);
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

    @PluginMethod
    public void wipeFree(PluginCall call) {
        if (!canReadStorage()) {
            call.reject("permission");
            return;
        }
        if (!wiping.compareAndSet(false, true)) {
            call.reject("กำลังล้างพื้นที่ว่างอยู่");
            return;
        }
        wipeCancel.set(false);
        String raw = call.getString("path");
        String method = call.getString("method", "dod");
        io.execute(() -> {
            File scratch = null;
            try {
                File volume = volumeRootFor(raw);
                if (volume == null || !volume.isDirectory()) {
                    finishReject(call, "เขียนไดรฟ์นี้ไม่ได้");
                    return;
                }
                scratch = new File(volume, ".ash-wipe");
                deleteTree(scratch);
                StatFs stat = new StatFs(volume.getAbsolutePath());
                long available = stat.getAvailableBytes();
                long keep = 128L * 1024 * 1024;
                if (available <= keep + 8L * 1024 * 1024) {
                    finishReject(call, "พื้นที่ว่างเหลือน้อยเกินไป");
                    return;
                }
                long goal = available - keep;
                if (!scratch.mkdirs() && !scratch.isDirectory()) {
                    finishReject(call, "สร้างไฟล์เขียนทับไม่ได้");
                    return;
                }
                String label = label(volume);
                String[] passes = passesFor(method);
                List<File> parts = new ArrayList<>();
                byte[] buf = new byte[1024 * 1024];
                long fileCap = 512L * 1024 * 1024;
                long wiped = 0;
                for (int pass = 0; pass < passes.length; pass++) {
                    if (wipeCancel.get()) break;
                    if (pass == 0) {
                        long left = goal;
                        int index = 0;
                        while (left > 0 && !wipeCancel.get()) {
                            File part = new File(scratch, "part-" + index);
                            long span = Math.min(fileCap, left);
                            long wrote = writePattern(part, span, passes[pass], buf, pass, passes.length, wiped, goal, label);
                            if (wrote <= 0) break;
                            parts.add(part);
                            wiped += wrote;
                            left -= wrote;
                            index++;
                            if (wrote < span) break;
                        }
                        goal = Math.max(wiped, 1);
                    } else {
                        long done = 0;
                        for (File part : parts) {
                            if (wipeCancel.get()) break;
                            long wrote = writePattern(part, part.length(), passes[pass], buf, pass, passes.length, done, goal, label);
                            done += wrote;
                        }
                    }
                }
                deleteTree(scratch);
                JSObject done = new JSObject();
                done.put("ok", !wipeCancel.get());
                done.put("cancelled", wipeCancel.get());
                done.put("bytes", wiped);
                done.put("passes", passes.length);
                finishResolve(call, done);
            } catch (Exception ex) {
                deleteTree(scratch);
                finishReject(call, ex.getMessage() == null ? "ล้างพื้นที่ว่างไม่สำเร็จ" : ex.getMessage());
            } finally {
                wiping.set(false);
                wipeCancel.set(false);
            }
        });
    }

    @PluginMethod
    public void cancelWipe(PluginCall call) {
        wipeCancel.set(true);
        JSObject data = new JSObject();
        data.put("ok", true);
        call.resolve(data);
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
                try {
                    channel.force(true);
                } catch (IOException ignored) {
                }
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

    private long writePattern(File file, long length, String kind, byte[] buf, int pass, int passes, long doneBefore, long goal, String label) throws IOException {
        long written = 0;
        try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
            while (written < length) {
                if (wipeCancel.get()) break;
                int n = (int) Math.min(buf.length, length - written);
                fill(buf, n, kind);
                try {
                    raf.write(buf, 0, n);
                } catch (IOException ex) {
                    if (isNoSpace(ex)) break;
                    throw ex;
                }
                written += n;
                if ((written / buf.length) % 4 == 0 || written >= length) {
                    long totalWritten = doneBefore + written;
                    int percent = goal <= 0 ? 0 : (int) Math.min(100, ((pass * goal) + totalWritten) * 100 / (passes * goal));
                    emitWipe(label, pass + 1, passes, percent, totalWritten, goal);
                }
            }
            try {
                raf.getChannel().force(true);
            } catch (IOException ignored) {
            }
        }
        return written;
    }

    private void emitWipe(String name, int pass, int passes, int percent, long written, long goal) {
        JSObject data = new JSObject();
        data.put("mode", "wipe");
        data.put("name", name);
        data.put("pass", pass);
        data.put("passes", passes);
        data.put("percent", percent);
        data.put("written", written);
        data.put("goal", goal);
        Activity activity = getActivity();
        if (activity == null) notifyListeners("progress", data);
        else activity.runOnUiThread(() -> notifyListeners("progress", data));
    }

    private boolean isNoSpace(IOException ex) {
        String message = ex.getMessage();
        if (message == null) return false;
        String lower = message.toLowerCase();
        return lower.contains("no space") || lower.contains("enospc") || lower.contains("not enough space");
    }

    private void deleteTree(File dir) {
        if (dir == null || !dir.exists()) return;
        File[] kids = dir.listFiles();
        if (kids != null) {
            for (File kid : kids) {
                if (kid.isDirectory()) deleteTree(kid);
                else kid.delete();
            }
        }
        dir.delete();
    }

    private File volumeRootFor(String raw) throws IOException {
        File file = resolveAllowed(raw);
        File best = null;
        int bestLen = -1;
        for (Volume volume : discoverVolumes()) {
            String root = volume.dir.getCanonicalPath();
            String path = file.getPath();
            if (path.equals(root) || path.startsWith(root + File.separator)) {
                if (root.length() > bestLen) {
                    best = volume.dir;
                    bestLen = root.length();
                }
            }
        }
        return best == null ? primaryRoot() : best;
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
        for (Volume volume : discoverVolumes()) {
            if (!volume.removable) continue;
            putShortcut(shortcuts, volume.name, volume.dir);
        }
        data.put("shortcuts", shortcuts);
        JSArray drives = new JSArray();
        for (Volume volume : discoverVolumes()) {
            JSObject item = new JSObject();
            item.put("name", volume.name);
            item.put("path", volume.dir.getAbsolutePath());
            item.put("removable", volume.removable);
            try {
                StatFs stat = new StatFs(volume.dir.getAbsolutePath());
                item.put("free", stat.getAvailableBytes());
                item.put("total", stat.getTotalBytes());
            } catch (Exception ignored) {
                item.put("free", 0);
                item.put("total", 0);
            }
            drives.put(item);
        }
        data.put("drives", drives);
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
        for (Volume volume : discoverVolumes()) {
            if (volume.dir.getAbsolutePath().equals(dir.getAbsolutePath())) return volume.name;
        }
        if (isStorageRoot(dir)) return "เครื่องนี้";
        return dir.getName();
    }

    private File primaryRoot() {
        File root = Environment.getExternalStorageDirectory();
        return root == null ? new File("/storage/emulated/0") : root;
    }

    private boolean isVolumeRoot(File dir) {
        String path = dir.getAbsolutePath();
        for (Volume volume : discoverVolumes()) {
            if (volume.dir.getAbsolutePath().equals(path)) return true;
        }
        return false;
    }

    private JSObject volumeEntry(Volume volume) {
        JSObject item = new JSObject();
        item.put("name", volume.name);
        item.put("path", volume.dir.getAbsolutePath());
        item.put("dir", true);
        item.put("size", 0);
        item.put("mtime", volume.dir.lastModified());
        return item;
    }

    private List<Volume> discoverVolumes() {
        Map<String, Volume> found = new LinkedHashMap<>();
        File primary = primaryRoot();
        if (primary.isDirectory()) found.put(primary.getAbsolutePath(), new Volume("เครื่องนี้", primary, false));
        StorageManager manager = (StorageManager) getContext().getSystemService(Context.STORAGE_SERVICE);
        if (manager != null) {
            for (StorageVolume volume : manager.getStorageVolumes()) {
                String state = volume.getState();
                if (!Environment.MEDIA_MOUNTED.equals(state) && !Environment.MEDIA_MOUNTED_READ_ONLY.equals(state)) continue;
                File dir = volumeDirectory(volume);
                if (dir == null || !dir.isDirectory()) continue;
                String path = dir.getAbsolutePath();
                if (found.containsKey(path)) continue;
                String name = volume.getDescription(getContext());
                if (name == null || name.trim().isEmpty()) name = volume.isRemovable() ? "OTG" : dir.getName();
                String lower = name.toLowerCase();
                if (volume.isRemovable() && !lower.contains("otg") && !lower.contains("usb")) name = "OTG · " + name;
                found.put(path, new Volume(name, dir, volume.isRemovable()));
            }
        }
        File storage = new File("/storage");
        File[] kids = storage.listFiles();
        if (kids != null) {
            for (File kid : kids) {
                if (!kid.isDirectory()) continue;
                String folder = kid.getName();
                if (folder.equals("emulated") || folder.equals("self")) continue;
                if (found.containsKey(kid.getAbsolutePath())) continue;
                found.put(kid.getAbsolutePath(), new Volume("OTG · " + folder, kid, true));
            }
        }
        return new ArrayList<>(found.values());
    }

    private File volumeDirectory(StorageVolume volume) {
        if (Build.VERSION.SDK_INT >= 30) {
            File dir = volume.getDirectory();
            if (dir != null) return dir;
        }
        String uuid = volume.getUuid();
        if (uuid != null && !uuid.isEmpty()) {
            File dir = new File("/storage", uuid);
            if (dir.isDirectory()) return dir;
        }
        if (!volume.isRemovable()) return primaryRoot();
        return null;
    }

    private static final class Volume {
        final String name;
        final File dir;
        final boolean removable;

        Volume(String name, File dir, boolean removable) {
            this.name = name;
            this.dir = dir;
            this.removable = removable;
        }
    }
}
