package com.roblox.cloner;

import com.android.apksig.ApkVerifier;
import java.io.File;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.util.HashSet;
import java.util.Set;

/** Compare the complete set of current signing certificates, ignoring signer order. */
public final class ReLifeApkSigners {
    private ReLifeApkSigners() {}

    private static String fingerprint(byte[] certificate) throws Exception {
        if (certificate == null || certificate.length == 0) throw new IllegalArgumentException();
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(certificate);
        StringBuilder hex = new StringBuilder(64);
        for (byte b : digest) hex.append(Integer.toHexString(0x100 | (b & 255)), 1, 3);
        return hex.toString();
    }

    private static Set<String> read(byte[][] reported, File apk, int sdk) {
        Set<String> signers = new HashSet<>();
        try {
            if (reported != null && reported.length > 0) {
                for (byte[] cert : reported) signers.add(fingerprint(cert));
            } else {
                // Some Android builds return package metadata without SigningInfo.
                // Only trust certificates from a verified APK on this platform.
                ApkVerifier.Result result = new ApkVerifier.Builder(apk)
                        .setMinCheckedPlatformVersion(sdk)
                        .setMaxCheckedPlatformVersion(sdk)
                        .build().verify();
                if (result.isVerified()) {
                    for (X509Certificate cert : result.getSignerCertificates()) {
                        signers.add(fingerprint(cert.getEncoded()));
                    }
                }
            }
        } catch (Exception | LinkageError e) {
            signers.clear();
        }
        return signers;
    }

    public static String check(byte[][] installed, File baseApk, byte[][] download, File updateApk, int sdk) {
        Set<String> current = read(installed, baseApk, sdk);
        if (current.isEmpty()) return "Could not verify installed ReLife. Keep it installed and try Android’s Update option.";
        Set<String> incoming = read(download, updateApk, sdk);
        if (incoming.isEmpty()) return "Could not verify the APK signature. Download ReLife again from GitHub.";
        if (current.equals(incoming)) return "";
        String details = current.size() == 1 && incoming.size() == 1
                ? " Installed " + current.iterator().next().substring(0, 12)
                    + ", download " + incoming.iterator().next().substring(0, 12) + "."
                : "";
        return "ReLife signing certificates differ." + details + " Keep ReLife installed and get a build signed with the original key.";
    }
}
