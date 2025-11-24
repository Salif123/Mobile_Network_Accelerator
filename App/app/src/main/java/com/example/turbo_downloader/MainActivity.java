package com.example.turbo_downloader;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Bundle;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;

public class MainActivity extends AppCompatActivity {

    // UI Components
    private EditText etUrl;
    private TextView tvLog, tvWifiStatus, tvCellStatus, tvWifiSpeed, tvCellSpeed;
    private Button btnStart;

    // Network Objects
    private ConnectivityManager cm;
    private Network wifiNetwork = null;
    private Network cellNetwork = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        // Initialize UI
        etUrl = findViewById(R.id.etUrl);
        tvLog = findViewById(R.id.tvLog);
        tvWifiStatus = findViewById(R.id.tvWifiStatus);
        tvCellStatus = findViewById(R.id.tvCellStatus);
        // New Speed TextViews
        tvWifiSpeed = findViewById(R.id.tvWifiSpeed);
        tvCellSpeed = findViewById(R.id.tvCellSpeed);

        btnStart = findViewById(R.id.btnStart);

        cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        initializeNetworkCallbacks();

        btnStart.setOnClickListener(v -> {
            if (wifiNetwork != null && cellNetwork != null) {
                String url = etUrl.getText().toString();
                startSmartDownload(url);
            } else {
                log(getString(R.string.error_networks));
                Toast.makeText(this, R.string.toast_wait, Toast.LENGTH_SHORT).show();
            }
        });
    }

    // ---------------------------------------------------------
    // 1. NETWORK DISCOVERY
    // ---------------------------------------------------------
    private void initializeNetworkCallbacks() {
        // Request Wi-Fi
        NetworkRequest wifiReq = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build();
        cm.requestNetwork(wifiReq, new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(@NonNull Network network) {
                wifiNetwork = network;
                runOnUiThread(() -> {
                    tvWifiStatus.setText(R.string.wifi_connected);
                    tvWifiStatus.setTextColor(0xFF00FF00);
                    log("Wi-Fi Interface Acquired.");
                });
            }
            @Override
            public void onLost(@NonNull Network network) {
                wifiNetwork = null;
                runOnUiThread(() -> {
                    tvWifiStatus.setText(R.string.wifi_lost);
                    tvWifiStatus.setTextColor(0xFFFF0000);
                });
            }
        });

        // Request Cellular
        NetworkRequest cellReq = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR).build();
        cm.requestNetwork(cellReq, new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(@NonNull Network network) {
                cellNetwork = network;
                runOnUiThread(() -> {
                    tvCellStatus.setText(R.string.data_connected);
                    tvCellStatus.setTextColor(0xFF00FF00);
                    log("Cellular Interface Acquired.");
                });
            }
            @Override
            public void onLost(@NonNull Network network) {
                cellNetwork = null;
                runOnUiThread(() -> {
                    tvCellStatus.setText(R.string.data_lost);
                    tvCellStatus.setTextColor(0xFFFF0000);
                });
            }
        });
    }

    // ---------------------------------------------------------
    // 2. SMART SPEED LOGIC
    // ---------------------------------------------------------
    private void startSmartDownload(String urlString) {
        btnStart.setEnabled(false);
        log(">>> ANALYZING NETWORK SPEEDS <<<");

        // Reset Speed UI
        runOnUiThread(() -> {
            tvWifiSpeed.setText(R.string.speed_calculating);
            tvCellSpeed.setText(R.string.speed_calculating);
        });

        new Thread(() -> {
            try {
                // 1. Get File Size
                long totalSize = getFileSize(urlString);
                if (totalSize <= 0) {
                    log("Error: Could not get file size.");
                    // Re-enable button if we fail early
                    runOnUiThread(() -> btnStart.setEnabled(true));
                    return;
                }
                log("File Size: " + (totalSize / 1024 / 1024) + " MB");

                // 2. Measure Speed (Download ~200KB on each)
                double wifiMBps = measureSpeed(urlString, wifiNetwork, "Wi-Fi");
                double cellMBps = measureSpeed(urlString, cellNetwork, "Cellular");

                // Update UI with real speeds (FIXED: Added Locale.US)
                runOnUiThread(() -> {
                    tvWifiSpeed.setText(String.format(Locale.US, "%.2f MB/s", wifiMBps));
                    tvCellSpeed.setText(String.format(Locale.US, "%.2f MB/s", cellMBps));
                });

                // FIXED: Added Locale.US
                log("Speeds -> Wi-Fi: " + String.format(Locale.US, "%.2f", wifiMBps) + " MB/s | Cell: " + String.format(Locale.US, "%.2f", cellMBps) + " MB/s");

                // 3. Calculate Ratio
                double totalSpeed = wifiMBps + cellMBps;
                double wifiRatio = 0.5; // Default 50/50

                if (totalSpeed > 0) {
                    wifiRatio = wifiMBps / totalSpeed;
                }

                // Safety clamp: Don't give one network less than 10% or more than 90%
                if (wifiRatio < 0.1) wifiRatio = 0.1;
                if (wifiRatio > 0.9) wifiRatio = 0.9;

                long splitPoint = (long) (totalSize * wifiRatio);

                log("Optimization: Wi-Fi gets " + (int)(wifiRatio*100) + "% | Cell gets " + (int)((1.0-wifiRatio)*100) + "%");

                // 4. Start Download with dynamic split
                runParallelDownload(urlString, totalSize, splitPoint);

            } catch (Exception e) {
                log("Error: " + e.getMessage());
                runOnUiThread(() -> btnStart.setEnabled(true));
            }
            // FIXED: Removed empty finally block.
            // Button is enabled in runParallelDownload's finally or the catch block above.
        }).start();
    }

    // NEW FUNCTION: Measures speed by downloading a small chunk
    private double measureSpeed(String urlStr, Network network, String name) {
        try {
            long start = System.currentTimeMillis();

            HttpURLConnection conn = (HttpURLConnection) network.openConnection(new URL(urlStr));
            // Download 200KB chunk for testing (bytes 0-204800)
            conn.setRequestProperty("Range", "bytes=0-204800");
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);

            InputStream is = conn.getInputStream();
            byte[] buffer = new byte[4096];
            long totalRead = 0;
            while (is.read(buffer) > 0) {
                totalRead += buffer.length;
            }
            is.close();

            long end = System.currentTimeMillis();
            double seconds = (end - start) / 1000.0;

            if (seconds == 0) return 0.1; // Prevent divide by zero

            // Speed in MB/s
            double speed = (totalRead / 1024.0 / 1024.0) / seconds;
            return speed;

        } catch (Exception e) {
            log(name + " Speed Test Failed: " + e.getMessage());
            return 0.001; // Return tiny speed on failure
        }
    }

    private void runParallelDownload(String urlString, long totalSize, long splitPoint) {
        try {
            File part1 = new File(getCacheDir(), "part1.dat");
            File part2 = new File(getCacheDir(), "part2.dat");

            // FIXED: Check result of delete() to satisfy warning
            if(part1.exists() && !part1.delete()) log("Warning: Failed to clear part1");
            if(part2.exists() && !part2.delete()) log("Warning: Failed to clear part2");

            // Thread 1: Wi-Fi (Start -> SplitPoint)
            Thread t1 = new Thread(() -> downloadSegment(urlString, wifiNetwork, 0, splitPoint, part1, "Wi-Fi"));

            // Thread 2: Cellular (SplitPoint+1 -> End)
            Thread t2 = new Thread(() -> downloadSegment(urlString, cellNetwork, splitPoint + 1, totalSize, part2, "Cellular"));

            t1.start();
            t2.start();
            t1.join();
            t2.join();

            if (part1.length() > 0 && part2.length() > 0) {
                mergeFiles(part1, part2);

                // FIXED: Check result of delete() to satisfy warning
                boolean p1Del = part1.delete();
                boolean p2Del = part2.delete();
                if(p1Del && p2Del) log("Cleanup Complete.");
            } else {
                log("Download Failed. Check logs.");
            }
        } catch (Exception e) {
            log("Error: " + e.getMessage());
        } finally {
            runOnUiThread(() -> btnStart.setEnabled(true));
        }
    }

    // Helper: Get Size (Existing)
    private long getFileSize(String urlStr) {
        try {
            HttpURLConnection conn = (HttpURLConnection) wifiNetwork.openConnection(new URL(urlStr));
            conn.setRequestMethod("HEAD");
            return conn.getContentLengthLong();
        } catch (Exception e) { return -1; }
    }

    // Helper: Download Segment
    private void downloadSegment(String urlStr, Network network, long start, long end, File outFile, String interfaceName) {
        try {
            log("[" + interfaceName + "] Downloading " + (end-start)/1024/1024 + " MB...");
            HttpURLConnection conn = (HttpURLConnection) network.openConnection(new URL(urlStr));
            conn.setRequestProperty("Range", "bytes=" + start + "-" + end);
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("User-Agent", "Android-Turbo-Downloader");
            conn.setConnectTimeout(30000);
            conn.setReadTimeout(30000);

            if (conn.getResponseCode() / 100 != 2) {
                log("[" + interfaceName + "] Error: " + conn.getResponseCode());
                return;
            }

            InputStream is = conn.getInputStream();
            FileOutputStream fos = new FileOutputStream(outFile);
            byte[] buffer = new byte[8192];
            int len;
            while ((len = is.read(buffer)) > 0) fos.write(buffer, 0, len);

            fos.close();
            is.close();
            log("[" + interfaceName + "] Done.");
        } catch (Exception e) {
            log("[" + interfaceName + "] FAIL: " + e.getMessage());
            // FIXED: Check result of delete()
            if(outFile.exists() && !outFile.delete()) {
                log("Warning: Failed to delete corrupt part file.");
            }
        }
    }

    // Helper: Merge (Existing)
    private void mergeFiles(File f1, File f2) {
        log("Merging files...");
        File finalFile = new File(getFilesDir(), "final_download.zip");
        try (FileOutputStream fos = new FileOutputStream(finalFile);
             FileInputStream fis1 = new FileInputStream(f1);
             FileInputStream fis2 = new FileInputStream(f2)) {
            byte[] buf = new byte[8192];
            int len;
            while ((len = fis1.read(buf)) > 0) fos.write(buf, 0, len);
            while ((len = fis2.read(buf)) > 0) fos.write(buf, 0, len);
            log("SUCCESS! Saved to: " + finalFile.getAbsolutePath());
        } catch (Exception e) { log("Merge Failed: " + e.getMessage()); }
    }

    private void log(String msg) {
        runOnUiThread(() -> tvLog.append("\n" + msg));
    }
}