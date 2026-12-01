package com.vantadns.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.widget.ScrollView;
import android.widget.TextView;

/** First-run VPN disclosure and in-app third-party license notices. */
final class Legal {
    static final String CONTACT_EMAIL = "itsmebk2007@gmail.com";

    static void showVpnDisclosure(Activity activity, Runnable onAccept) {
        float dp = activity.getResources().getDisplayMetrics().density;
        int pad = (int) (22 * dp);
        TextView t = new TextView(activity);
        t.setText("Before starting protection, please review how VantaDNS uses Android's VPN:\n\n"
                + "• Local on-device VPN: VantaDNS creates a local VPN tunnel on your phone to filter DNS "
                + "lookups (and selected apps' traffic if you turn on Ad-Strict). No traffic is routed "
                + "through any VantaDNS server.\n"
                + "• Encrypted DNS resolvers: Allowed lookups are sent encrypted (DoH/DoT) straight to "
                + "Cloudflare, Google, or Quad9, which see those lookups.\n"
                + "• Zero logging: We do not log browsing history, collect analytics, or show ads.\n"
                + "• Disclaimer: Provided \"as is\" without warranty. Blocking ads/trackers may break "
                + "some apps, and VantaDNS is not a security guarantee.\n\n"
                + "Contact: " + CONTACT_EMAIL);
        t.setTextSize(14);
        t.setTextColor(Color.parseColor("#F1F5F9"));
        t.setPadding(pad, (int) (16 * dp), pad, (int) (8 * dp));
        ScrollView sv = new ScrollView(activity);
        sv.setBackgroundColor(Color.parseColor("#131A2B"));
        sv.addView(t);
        new AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("VPN & Privacy Disclosure")
                .setView(sv)
                .setCancelable(false)
                .setPositiveButton("Accept", (d, w) -> {
                    activity.getSharedPreferences("vanta", 0).edit()
                            .putBoolean("vpn_disclosed", true).apply();
                    onAccept.run();
                })
                .setNegativeButton("Decline", null)
                .show();
    }

    static void showLicenses(Activity activity) {
        float dp = activity.getResources().getDisplayMetrics().density;
        int pad = (int) (22 * dp);
        TextView t = new TextView(activity);
        t.setText("VantaDNS\n"
                + "Copyright (c) 2026 vincenzo-afk\n"
                + "License: MIT\n"
                + "Contact: " + CONTACT_EMAIL + "\n\n"
                + "Third-Party Blocklists & Components\n\n"
                + "1. HaGeZi DNS Blocklists\n"
                + "   github.com/hagezi/dns-blocklists\n"
                + "   License: GNU GPL v3.0\n\n"
                + "2. AdGuard DNS Filter\n"
                + "   github.com/AdguardTeam/AdGuardSDNSFilter\n"
                + "   License: GNU GPL v3.0\n\n"
                + "3. StevenBlack Unified Hosts\n"
                + "   github.com/StevenBlack/hosts\n"
                + "   License: MIT\n\n"
                + "4. hev-socks5-tunnel (Ad-Strict native tunnel)\n"
                + "   github.com/heiher/hev-socks5-tunnel\n"
                + "   License: MIT\n\n"
                + "--- MIT License ---\n"
                + "Permission is hereby granted, free of charge, to any person obtaining a copy "
                + "of this software and associated documentation files (the \"Software\"), to deal "
                + "in the Software without restriction, including without limitation the rights "
                + "to use, copy, modify, merge, publish, distribute, sublicense, and/or sell "
                + "copies of the Software, and to permit persons to whom the Software is "
                + "furnished to do so, subject to the following conditions:\n\n"
                + "The above copyright notice and this permission notice shall be included in all "
                + "copies or substantial portions of the Software.\n\n"
                + "THE SOFTWARE IS PROVIDED \"AS IS\", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR "
                + "IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, "
                + "FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE "
                + "AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER "
                + "LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, "
                + "OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.\n\n"
                + "--- GNU GPL v3.0 (HaGeZi, AdGuard) ---\n"
                + "Distributed under the GNU General Public License v3.0 WITHOUT ANY WARRANTY.\n"
                + "Full text: https://www.gnu.org/licenses/gpl-3.0.txt");
        t.setTextSize(13);
        t.setTextColor(Color.parseColor("#F1F5F9"));
        t.setPadding(pad, (int) (16 * dp), pad, (int) (8 * dp));
        ScrollView sv = new ScrollView(activity);
        sv.setBackgroundColor(Color.parseColor("#131A2B"));
        sv.addView(t);
        new AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Third-party licenses")
                .setView(sv)
                .setPositiveButton("Close", null)
                .show();
    }
}
