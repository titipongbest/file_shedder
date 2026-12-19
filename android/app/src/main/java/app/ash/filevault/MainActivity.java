package app.ash.filevault;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import androidx.activity.OnBackPressedCallback;
import androidx.core.app.ActivityCompat;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    private static final int STORAGE_REQUEST = 4101;
    private AlertDialog permissionDialog;
    private boolean askedRuntime;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        registerPlugin(DeviceFilesPlugin.class);
        super.onCreate(savedInstanceState);
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (getBridge() == null || getBridge().getWebView() == null) {
                    finish();
                    return;
                }
                getBridge().getWebView().evaluateJavascript(
                    "(function(){try{return window.__ashBack&&window.__ashBack()?'1':'0'}catch(e){return '0'}})()",
                    value -> {
                        if (value != null && value.contains("1")) return;
                        finish();
                    }
                );
            }
        });
    }

    @Override
    public void onResume() {
        super.onResume();
        if (hasStorage()) {
            dismissPermissionDialog();
            notifyWeb();
            return;
        }
        askForStorage();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == STORAGE_REQUEST && hasStorage()) notifyWeb();
    }

    private boolean hasStorage() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return ActivityCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            && ActivityCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void askForStorage() {
        if (isFinishing()) return;
        if (permissionDialog != null && permissionDialog.isShowing()) return;
        if (Build.VERSION.SDK_INT >= 30) {
            permissionDialog = new AlertDialog.Builder(this)
                .setTitle("ขอสิทธิ์เข้าถึงไฟล์")
                .setMessage("ASH ต้องได้รับสิทธิ์เข้าถึงไฟล์ทั้งหมด จึงจะเปิดโฟลเดอร์ในเครื่องและเขียนทับก่อนลบได้\n\nหน้าถัดไปให้เปิด \"อนุญาตการจัดการไฟล์ทั้งหมด\"")
                .setCancelable(false)
                .setPositiveButton("อนุญาต", (dialog, which) -> openAllFilesSettings())
                .setNegativeButton("ภายหลัง", null)
                .create();
            permissionDialog.show();
            return;
        }
        if (!askedRuntime) {
            askedRuntime = true;
            ActivityCompat.requestPermissions(this, new String[]{
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            }, STORAGE_REQUEST);
            return;
        }
        permissionDialog = new AlertDialog.Builder(this)
            .setTitle("ขอสิทธิ์เข้าถึงไฟล์")
            .setMessage("เปิดสิทธิ์พื้นที่เก็บข้อมูลให้ ASH ในการตั้งค่าแอป")
            .setCancelable(false)
            .setPositiveButton("ไปที่การตั้งค่า", (dialog, which) -> {
                Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                intent.setData(Uri.parse("package:" + getPackageName()));
                startActivity(intent);
            })
            .setNegativeButton("ภายหลัง", null)
            .create();
        permissionDialog.show();
    }

    private void openAllFilesSettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
            intent.setData(Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Exception ex) {
            startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
        }
    }

    private void dismissPermissionDialog() {
        if (permissionDialog != null && permissionDialog.isShowing()) permissionDialog.dismiss();
    }

    private void notifyWeb() {
        if (getBridge() == null || getBridge().getWebView() == null) return;
        getBridge().getWebView().evaluateJavascript("window.__ashPerm&&window.__ashPerm()", null);
    }
}
