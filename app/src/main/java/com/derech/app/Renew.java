package com.derech.app;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.view.View;
import android.widget.LinearLayout;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Updates the app from its download page. Files are checked against the published hash and the
 * app's own signing key before they are handed to the system installer.
 */
public class Renew extends BroadcastReceiver {
    /** Where updates are published. If empty, updates are off. */
    static String baseUrl = "https://raw.githubusercontent.com/Yehuda-Levy923/derech/main/";

    static final String LIST = "latest.json";
    static final String FILE = "Derech.apk";
    private static final int MAX_APK_BYTES = 30000000;
    private static final long CHECK_INTERVAL = 6 * 3600;
    static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    // Download progress, 100 while installing, or -1 when idle.
    static volatile int downloadPercent = -1;
    static volatile String problem;
    // The system's install confirmation, until it is answered.
    private static volatile Intent confirmIntent;
    static volatile Runnable onChange;

    private static final int MAX_TRIES = 10;
    // Wait between attempts while a new version is still being published.
    static long retryDelayMillis = 60000;
    // Starting again cancels earlier attempts.
    private static int attemptId;

    static final class Release {
        int code;
        String name;
        String changes;
        String sha256;
        String commit;
        long size;
        // Commit that contains the file, or null.
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("p", Context.MODE_PRIVATE);
    }

    private static void notifyChanged() {
        AppData.onMainThread(() -> {
            Runnable task = onChange;
            if (task != null) {
                task.run();
            }
        });
    }

    static int installedCode(Context context) {
        PackageInfo info = packageInfo(context);
        return info == null ? Integer.MAX_VALUE : info.versionCode;
    }

    static String installedName(Context context) {
        PackageInfo info = packageInfo(context);
        return info == null ? "" : info.versionName;
    }

    private static PackageInfo packageInfo(Context context) {
        try {
            return context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    static Release parseRelease(String json) {
        try {
            JSONObject object = new JSONObject(json);
            Release release = new Release();
            release.code = object.getInt("code");
            release.name = object.getString("name");
            release.changes = object.optString("what");
            release.sha256 = object.getString("sha256").toLowerCase(Locale.US);
            release.size = object.getLong("size");
            String at = object.optString("at");
            release.commit = at.matches("[0-9a-f]{40}") ? at : null;
            return release.code > 0
                            && release.name.matches("[0-9.]{1,12}")
                            && release.sha256.matches("[0-9a-f]{64}")
                            && release.size > 0
                            && release.size < MAX_APK_BYTES
                            && release.changes.length() < 400
                    ? release
                    : null;
        } catch (JSONException e) {
            return null;
        }
    }

    /** The newer version, or null if there is none. */
    static Release availableRelease(Context context) {
        if (baseUrl.length() == 0) {
            return null;
        }
        Release release = parseRelease(preferences(context).getString("renew", ""));
        return release != null && release.code > installedCode(context) ? release : null;
    }

    /**
     * Checks at most every six hours unless {@code now} is set. The callback runs on the main
     * thread.
     */
    static void checkForUpdate(Context caller, boolean now, BottomSheet.TextListener then) {
        Context context = caller.getApplicationContext();
        long since = AppData.now() - preferences(context).getLong("renewAt", 0);
        if (baseUrl.length() == 0 || !now && since >= 0 && since < CHECK_INTERVAL) {
            return;
        }
        EXECUTOR.execute(() -> {
            String say;
            try {
                String answer = new String(Http.get(baseUrl + LIST, null, 15000, 20000), "UTF-8");
                Release release = parseRelease(answer);
                if (release == null) {
                    throw new IOException("not a version list");
                }
                preferences(context)
                        .edit()
                        .putString("renew", answer)
                        .putLong("renewAt", AppData.now())
                        .apply();
                say = release.code > installedCode(context)
                        ? "Version " + release.name + " is ready"
                        : "You have the newest version";
            } catch (IOException e) {
                if (!now) {
                    // Try again in an hour.
                    preferences(context)
                            .edit()
                            .putLong("renewAt", AppData.now() - CHECK_INTERVAL + 3600)
                            .apply();
                }
                say = "Couldn't check just now";
            }
            String message = say;
            AppData.onMainThread(() -> {
                if (then != null) {
                    then.onText(message);
                }
            });
            notifyChanged();
        });
    }

    static void startUpdate(Activity activity) {
        Release release = availableRelease(activity);
        if (release == null) {
            return;
        }
        if (downloadPercent >= 0) {
            reopenConfirmation(activity);
            return;
        }
        if (!activity.getPackageManager().canRequestPackageInstalls()) {
            setWaiting(activity, true);
            problem = "Turn on \"Allow from this source\", then come back here";
            try {
                activity.startActivity(new Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.getPackageName())));
            } catch (RuntimeException e) {
                setWaiting(activity, false);
                problem = "Allow Derech to install apps in Android's settings, then try again";
            }
            notifyChanged();
            return;
        }
        setWaiting(activity, false);
        downloadAndInstall(activity.getApplicationContext(), release, 0);
    }

    private static void downloadAndInstall(Context context, Release release, int again) {
        problem = null;
        confirmIntent = null;
        downloadPercent = 0;
        int attempt = ++attemptId;
        notifyChanged();
        EXECUTOR.execute(() -> {
            try {
                Release current = release;
                if (again > 0) {
                    String answer = new String(Http.get(baseUrl + LIST, null, 15000, 20000), "UTF-8");
                    Release latest = parseRelease(answer);
                    if (latest != null && latest.code >= release.code) {
                        current = latest;
                        preferences(context).edit().putString("renew", answer).apply();
                    }
                }
                File apk = download(context, current);
                downloadPercent = 100;
                notifyChanged();
                install(context, apk);
            } catch (StaleFile e) {
                // The server can keep serving the previous file for a few minutes.
                if (again >= MAX_TRIES) {
                    reportProblem("The new version isn't there yet. Try again later");
                    return;
                }
                reportProblem("The new version is still going up. Derech tries again by itself in a minute");
                AppData.MAIN_THREAD.postDelayed(
                        () -> {
                            if (attempt == attemptId && downloadPercent < 0) {
                                downloadAndInstall(context, release, again + 1);
                            }
                        },
                        retryDelayMillis);
            } catch (IOException e) {
                reportProblem(
                        e instanceof BadFile
                                ? e.getMessage()
                                : "The download stopped. Check the connection and try again");
            } catch (RuntimeException e) {
                reportProblem(
                        "Android wouldn't take the new version (" + e.getClass().getSimpleName() + ")");
            }
        });
    }

    /** Persisted, because granting the permission can close the app. */
    private static void setWaiting(Context context, boolean on) {
        if (on) {
            preferences(context).edit().putLong("renewWaits", AppData.now()).commit();
        } else {
            preferences(context).edit().remove("renewWaits").apply();
        }
    }

    /** Returns false if there is no pending confirmation. */
    private static boolean reopenConfirmation(Activity activity) {
        Intent intent = confirmIntent;
        if (intent == null) {
            return false;
        }
        try {
            activity.startActivity(intent);
            return true;
        } catch (RuntimeException e) {
            confirmIntent = null;
            reportProblem("Android wouldn't show its install question");
            return false;
        }
    }

    static void openInBrowser(Activity activity) {
        Release release = availableRelease(activity);
        attemptId++;
        try {
            activity.startActivity(new Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse(release == null || release.commit == null ? baseUrl + FILE : commitUrl(release)))
                    .addCategory(Intent.CATEGORY_BROWSABLE));
            problem = "Your browser is getting Derech.apk. When it's there, tap it and choose Update";
        } catch (RuntimeException e) {
            problem = "No browser on this phone could open it";
        }
        notifyChanged();
    }

    /** Continues the update if the user has granted the permission. */
    static void onReturn(Activity activity) {
        long since = AppData.now() - preferences(activity).getLong("renewWaits", 0);
        if (since > 900 || since < 0) {
            return;
        }
        setWaiting(activity, false);
        if (activity.getPackageManager().canRequestPackageInstalls()) {
            startUpdate(activity);
        } else {
            problem = "Android needs that OK before Derech can update itself. Without it, use the browser";
            notifyChanged();
        }
    }

    private static void reportProblem(String message) {
        downloadPercent = -1;
        confirmIntent = null;
        problem = message;
        notifyChanged();
    }

    /** The server returned a different file than the one listed. */
    private static final class StaleFile extends IOException {
        StaleFile() {
            super("not up yet");
        }
    }

    private static final class BadFile extends IOException {
        BadFile(String message) {
            super(message);
        }
    }

    /** A URL that always serves this exact version. */
    static String commitUrl(Release release) {
        return baseUrl.replaceFirst("[^/]+/$", release.commit + "/") + FILE;
    }

    private static File download(Context context, Release release) throws IOException {
        if (release.commit != null) {
            try {
                return download(context, release, commitUrl(release));
            } catch (StaleFile e) {
                downloadPercent = 0;
            }
        }
        return download(context, release, baseUrl + FILE);
    }

    private static File download(Context context, Release release, String from) throws IOException {
        File apk = new File(context.getCacheDir(), "new.apk");
        HttpURLConnection connection = Http.open(from, 20000);
        try {
            if (connection.getResponseCode() == 404) {
                throw new StaleFile();
            }
            if (connection.getResponseCode() != 200) {
                throw new IOException("the server answered " + connection.getResponseCode());
            }
            MessageDigest digest = digest();
            InputStream in = connection.getInputStream();
            long all = 0;
            FileOutputStream output = new FileOutputStream(apk);
            try {
                byte[] chunk = new byte[1 << 14];
                for (int k; (k = in.read(chunk)) > 0; ) {
                    if ((all += k) > release.size) {
                        break;
                    }
                    output.write(chunk, 0, k);
                    digest.update(chunk, 0, k);
                    int now = (int) (all * 99 / release.size);
                    if (now > downloadPercent) {
                        downloadPercent = now;
                        notifyChanged();
                    }
                }
            } finally {
                output.close();
            }
            // Broken connections throw, so a wrong size means it is a different file.
            if (all != release.size || !hex(digest.digest()).equals(release.sha256)) {
                throw new StaleFile();
            }
        } finally {
            connection.disconnect();
        }
        if (!isGenuine(context, apk, release)) {
            apk.delete();
            throw new BadFile("That file isn't a newer Derech from the same maker, so it wasn't installed");
        }
        return apk;
    }

    /** Checks the package name, version and signing key. */
    @SuppressWarnings("deprecation")
    private static boolean isGenuine(Context context, File apk, Release release) {
        PackageManager packages = context.getPackageManager();
        int how = Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
        try {
            PackageInfo downloaded = packages.getPackageArchiveInfo(apk.getPath(), how);
            PackageInfo installed = packages.getPackageInfo(context.getPackageName(), how);
            if (downloaded == null
                    || !context.getPackageName().equals(downloaded.packageName)
                    || downloaded.versionCode <= installed.versionCode
                    || downloaded.versionCode != release.code) {
                return false;
            }
            Signature[] newSigners = signers(downloaded);
            Signature[] ownSigners = signers(installed);
            return newSigners != null && newSigners.length > 0 && Arrays.equals(newSigners, ownSigners);
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private static Signature[] signers(PackageInfo info) {
        return Build.VERSION.SDK_INT < 28
                ? info.signatures
                : info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners();
    }

    private static void install(Context context, File apk) throws IOException {
        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams parameters =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        parameters.setAppPackageName(context.getPackageName());
        parameters.setSize(apk.length());
        if (Build.VERSION.SDK_INT >= 31) {
            parameters.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        }
        int id = installer.createSession(parameters);
        PackageInstaller.Session session = installer.openSession(id);
        try {
            OutputStream output = session.openWrite("derech", 0, apk.length());
            FileInputStream in = new FileInputStream(apk);
            try {
                byte[] chunk = new byte[1 << 16];
                for (int k; (k = in.read(chunk)) > 0; ) {
                    output.write(chunk, 0, k);
                }
                session.fsync(output);
            } finally {
                in.close();
                output.close();
            }
            preferences(context).edit().putBoolean("renewed", true).commit();
            // The installer adds the result to this intent, so it can't be immutable.
            session.commit(PendingIntent.getBroadcast(
                            context,
                            95,
                            new Intent(context, Renew.class),
                            PendingIntent.FLAG_UPDATE_CURRENT
                                    | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0))
                    .getIntentSender());
        } finally {
            session.close();
        }
    }

    /** Only confirmations and failures arrive here, because a successful update closes the app. */
    @SuppressWarnings("deprecation")
    @Override
    public void onReceive(Context context, Intent intent) {
        if (!intent.hasExtra(PackageInstaller.EXTRA_STATUS)) {
            return;
        }
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirmation = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirmation == null) {
                reportProblem("Android didn't ask to install it");
                return;
            }
            // Keep the confirmation: Android silently drops it if the app isn't in front.
            downloadPercent = 100;
            confirmIntent = confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                context.startActivity(confirmIntent);
            } catch (RuntimeException e) {
                // It can still be opened from the update button.
            }
            notifyChanged();
            return;
        }
        if (status == PackageInstaller.STATUS_SUCCESS) {
            return;
        }
        preferences(context).edit().remove("renewed").apply();
        reportProblem(explainFailure(status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)));
    }

    private static String explainFailure(int status, String said) {
        switch (status) {
            case PackageInstaller.STATUS_FAILURE_ABORTED:
                return "Not installed: the question was closed or answered no";
            case PackageInstaller.STATUS_FAILURE_STORAGE:
                return "Not enough room on the phone for the new version";
            case PackageInstaller.STATUS_FAILURE_BLOCKED:
                return "The phone blocked it. That can be Play Protect, or Auto Blocker on a Samsung";
            case PackageInstaller.STATUS_FAILURE_CONFLICT:
                return "It clashes with the Derech that's on the phone";
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE:
                return "This phone can't run the new version";
            case PackageInstaller.STATUS_FAILURE_INVALID:
                return "Android says the file is damaged";
            default:
                return "Android wouldn't install it"
                        + (said == null || said.length() == 0
                                ? ""
                                : " (" + (said.length() > 80 ? said.substring(0, 80) : said) + ")");
        }
    }

    /** Notifies the user after an update, since the app was closed by it. */
    static void showUpdated(Context context) {
        new File(context.getCacheDir(), "new.apk").delete();
        if (!preferences(context).getBoolean("renewed", false)) {
            return;
        }
        preferences(context).edit().remove("renewed").apply();
        Notifications.show(
                context, "renew", 96, "Derech is updated to " + installedName(context), "Tap to open it", null, null);
    }

    /** Returns null if there is nothing to show. */
    static View statusRow(Activity activity, Ui ui) {
        Release release = availableRelease(activity);
        if (release == null) {
            return null;
        }
        LinearLayout column = ui.column();
        ui.pad(column, 14, 12, 14, 12);
        column.setBackgroundColor(ui.SURFACE);
        column.addView(ui.text("Derech " + release.name + " is ready", 18, ui.INK, Ui.MEDIUM));
        if (release.changes.length() > 0) {
            column.addView(ui.text(release.changes, 15, ui.MUTED, Ui.REGULAR), ui.fillWidth(0, 2, 0, 0));
        }
        if (problem != null) {
            column.addView(ui.text(problem, 15, ui.WARN, Ui.MEDIUM), ui.fillWidth(0, 4, 0, 0));
        }
        if (downloadPercent < 0 && GuideService.hasSavedRide(activity)) {
            column.addView(
                    ui.text(
                            "Your ride stops for a moment while it installs, then comes back",
                            15,
                            ui.MUTED,
                            Ui.REGULAR),
                    ui.fillWidth(0, 4, 0, 0));
        }
        String text = downloadPercent < 0
                ? "Update"
                : downloadPercent < 100
                        ? "Getting it, " + downloadPercent + "%"
                        : confirmIntent != null ? "Show Android's question" : "Installing. Derech closes for a moment";
        column.addView(ui.primaryButton(text, view -> startUpdate(activity)), ui.fillWidth(0, 10, 0, 0));
        if (downloadPercent < 0 || confirmIntent != null) {
            column.addView(
                    ui.secondaryButton("Or download it in the browser", view -> openInBrowser(activity)),
                    ui.fillWidth(0, 6, 0, 0));
        }
        return column;
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException(e);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder();
        for (byte value : bytes) {
            text.append(String.format("%02x", value));
        }
        return text.toString();
    }
}
