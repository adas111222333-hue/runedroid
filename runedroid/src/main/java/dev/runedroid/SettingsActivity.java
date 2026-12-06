package dev.runedroid;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;

import com.termux.x11.LoriePreferences;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

public class SettingsActivity extends AppCompatActivity {
    /** Key of a setting to scroll to when opening (e.g. from holding Fn on the game keyboard). */
    public static final String EXTRA_SCROLL_TO = "dev.runedroid.SCROLL_TO";
    /** Opened from inside the game: closing settings goes back to the game, not the main screen. */
    public static final String EXTRA_FROM_GAME = "dev.runedroid.FROM_GAME";

    /** Settings opened from the game (quick settings, holding Fn on the keyboard). */
    static Intent fromGame(android.content.Context c) {
        return new Intent(c, SettingsActivity.class).putExtra(EXTRA_FROM_GAME, true);
    }

    @Override
    protected void onPause() {
        super.onPause();
        // A changed UI scale or "Leave room for the second client" applies to the next client
        // you open, without restarting the game.
        new Settings(this).updateClientScales(this);
    }

    @Override
    public void finish() {
        // The game window lives in its own task, so settings open on top of the main screen;
        // without this, Back would land there instead of in the game.
        if (getIntent().getBooleanExtra(EXTRA_FROM_GAME, false) && GameService.running && !isChangingConfigurations())
            startActivity(new Intent(this, com.termux.x11.MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        super.finish();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getSupportActionBar() != null)
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        if (savedInstanceState == null)
            getSupportFragmentManager().beginTransaction()
                    .replace(android.R.id.content, new Fragment())
                    .commit();
    }

    @Override
    public boolean onSupportNavigateUp() {
        finish();
        return true;
    }

    public static class Fragment extends PreferenceFragmentCompat {
        private final ActivityResultLauncher<String[]> pickCredentials =
                registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::importCredentials);
        private final ActivityResultLauncher<String> createBackup =
                registerForActivityResult(new ActivityResultContracts.CreateDocument("application/zip"), this::writeBackup);
        private final ActivityResultLauncher<String[]> pickBackup =
                registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::confirmRestore);
        private static final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());

        /** Roomier rows that are easier on the eyes: our own layouts for every setting. */
        private static void spaceOut(androidx.preference.PreferenceGroup g) {
            for (int i = 0; i < g.getPreferenceCount(); i++) {
                Preference p = g.getPreference(i);
                p.setIconSpaceReserved(false);
                p.setSingleLineTitle(false);
                if (p instanceof androidx.preference.PreferenceCategory) {
                    p.setLayoutResource(R.layout.rd_pref_category);
                    spaceOut((androidx.preference.PreferenceGroup) p);
                } else if (p instanceof androidx.preference.SeekBarPreference) {
                    p.setLayoutResource(R.layout.rd_pref_seekbar);
                } else {
                    p.setLayoutResource(R.layout.rd_pref);
                    if (p instanceof androidx.preference.SwitchPreferenceCompat)
                        p.setWidgetLayoutResource(R.layout.rd_pref_check); // the game's tick / cross
                    if (p instanceof androidx.preference.PreferenceGroup) spaceOut((androidx.preference.PreferenceGroup) p);
                }
            }
        }

        // ------------------------------------------------------------ tabs, search, cards

        /** The tabs: top-level categories in runedroid_prefs.xml, one shown at a time. */
        static final String[] TABS = {"tab_controls", "tab_buttons", "tab_keyboard", "tab_graphics", "tab_game", "tab_app"};
        private static final String TAB_PREF = "rd_settings_tab";
        private final java.util.List<androidx.preference.PreferenceCategory> tabs = new java.util.ArrayList<>();
        private final java.util.Map<Preference, CharSequence> sectionTitles = new java.util.HashMap<>();
        private int tab;
        private String query = "";
        private android.widget.LinearLayout chips;
        private android.widget.HorizontalScrollView chipScroll;
        private android.widget.TextView empty;

        /** Extra words a setting can be found by (what people might type instead of its title). */
        private static final java.util.Map<String, String> KEYWORDS = new java.util.HashMap<>();
        static {
            KEYWORDS.put("touchMode", "mouse cursor tap click trackpad touch");
            KEYWORDS.put("rd_rl_setup", "gpu plugin fps unlock smooth laggy slow recommended runelite settings");
            KEYWORDS.put("rd_discord", "discord community help server chat support");
            KEYWORDS.put("rd_auto_afk", "afk automatic idle black screen battery timer minutes");
            KEYWORDS.put("rd_split_saver", "split screen fps battery background chrome browser glitch stutter");
            KEYWORDS.put("rd_links_beside", "wiki links browser split screen side beside adjacent chrome");
            KEYWORDS.put("rd_mouse_back", "mouse side button 4 back thumb bind space key questing");
            KEYWORDS.put("rd_mouse_forward", "mouse side button 5 forward thumb bind shift drop key");
            KEYWORDS.put("pointerCapture", "mouse lock capture pointer speed sensitivity dpi");
            KEYWORDS.put("capturedPointerSpeedFactor", "mouse speed sensitivity dpi pointer fast slow");
            KEYWORDS.put("invertScrolling", "mouse wheel scroll reverse invert zoom");
            KEYWORDS.put("rd_kb_hold_symbols", "symbols punctuation ?123 long press hold keyboard special characters numbers");
            KEYWORDS.put("rd_key_buttons", "custom key button hotkey esc space f1 f-keys shortcut");
            KEYWORDS.put("rd_show_afk", "afk idle black screen dark sleep battery burn");
            KEYWORDS.put("rd_render_scale", "resolution sharpness quality fps blurry");
            KEYWORDS.put("rd_render_scale_portrait", "resolution sharpness quality fps blurry vertical");
            KEYWORDS.put("rd_ui_scale", "size bigger smaller interface");
            KEYWORDS.put("rd_glthread", "fps performance speed");
            KEYWORDS.put("rd_sustained", "fps throttle heat performance");
            KEYWORDS.put("rd_present", "fps vsync performance");
            KEYWORDS.put("rd_renderer", "gpu cpu driver graphics");
            KEYWORDS.put("rd_heap", "ram memory");
            KEYWORDS.put("rd_sound", "audio volume mute");
            KEYWORDS.put("rd_sound_from", "audio volume mute two clients");
            KEYWORDS.put("rd_dual_clients", "multi second account alt multilog split");
            KEYWORDS.put("rd_camera_style", "joystick stick arrows");
            KEYWORDS.put("rd_show_camera", "joystick stick rotate");
            KEYWORDS.put("rd_keyboard_mode", "typing ime android built-in");
            KEYWORDS.put("forceOrientation", "portrait landscape rotate rotation vertical");
            KEYWORDS.put("rd_haptics", "vibration vibrate feedback");
            KEYWORDS.put("rd_battery_saver", "fps unfocused background");
            KEYWORDS.put("rd_background", "afk screen off");
            KEYWORDS.put("rd_jagex_login", "account login sign in");
            KEYWORDS.put("rd_show_quick", "quick settings gear");
            KEYWORDS.put("rd_pinch_zoom", "zoom camera");
            KEYWORDS.put("rd_tap_wiggle", "tap tolerance slop precision drag finger");
            KEYWORDS.put("rd_menu_slide_pick", "right click menu long press slide release pick option");
            KEYWORDS.put("rd_two_finger_keys", "arrow keys joystick stick camera rotate two finger");
            KEYWORDS.put("rd_world_drag_camera", "one finger drag swipe camera rotate world mobile zones");
            for (String k : new String[]{"rd_pad_help", "rd_pad_speed", "rd_pad_x", "rd_pad_y", "rd_pad_l2", "rd_pad_r2", "rd_pad_r3"})
                KEYWORDS.put(k, "controller gamepad joystick bluetooth handheld xbox playstation");
            KEYWORDS.put("rd_stylus_mouse", "stylus pen s-pen pencil");
            KEYWORDS.put("rd_two_layout_land", "two clients side by side stacked layout landscape split");
            KEYWORDS.put("rd_two_layout_port", "two clients side by side stacked layout portrait split");
            KEYWORDS.put("rd_afk_wake", "afk screen black dim small idle logout wake oled battery");
            KEYWORDS.put("rd_two_keep_room", "two clients second account size ui scale bigger reopen");
            for (String k : new String[]{"rd_gyro", "rd_gyro_button", "rd_gyro_speed"})
                KEYWORDS.put(k, "gyro gyroscope motion tilt aim controller gamepad");
            KEYWORDS.put("rd_fade_idle", "fade hide transparent dim");
            KEYWORDS.put("rd_low_battery", "battery power saving low");
            KEYWORDS.put("rd_temp_unit", "temperature celsius fahrenheit heat");
        }

        @Override
        public android.view.View onCreateView(@androidx.annotation.NonNull android.view.LayoutInflater inflater,
                                              android.view.ViewGroup container, Bundle savedInstanceState) {
            android.view.View list = super.onCreateView(inflater, container, savedInstanceState);
            android.content.Context c = requireContext();
            android.widget.LinearLayout root = new android.widget.LinearLayout(c);
            root.setOrientation(android.widget.LinearLayout.VERTICAL);
            root.setFocusableInTouchMode(true); // the search box doesn't pop the keyboard up on open

            // Search box.
            android.widget.FrameLayout box = new android.widget.FrameLayout(c);
            android.widget.EditText search = new android.widget.EditText(c);
            search.setHint(R.string.rd_settings_search);
            search.setSingleLine(true);
            search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
            search.setTypeface(OsrsStyle.font(c));
            search.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16);
            search.setTextColor(OsrsStyle.TEXT);
            search.setHintTextColor(OsrsStyle.DIM);
            OsrsStyle.Bevel sb = new OsrsStyle.Bevel(c, false); // a sunken box, like the game's text fields
            sb.set(OsrsStyle.CARD, true);
            search.setBackground(sb);
            search.setPadding(dp(16), dp(12), dp(48), dp(12));
            box.addView(search, new android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
            android.widget.TextView clear = new android.widget.TextView(c);
            clear.setText("\u2715"); // ✕
            clear.setGravity(android.view.Gravity.CENTER);
            OsrsStyle.text(clear, OsrsStyle.ORANGE);
            clear.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16);
            clear.setVisibility(android.view.View.GONE);
            clear.setOnClickListener(v -> search.setText(""));
            box.addView(clear, new android.widget.FrameLayout.LayoutParams(dp(48), dp(48),
                    android.view.Gravity.END | android.view.Gravity.CENTER_VERTICAL));
            search.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence t, int a, int b, int n) {}
                @Override public void onTextChanged(CharSequence t, int a, int b, int n) {}
                @Override public void afterTextChanged(android.text.Editable e) {
                    query = e.toString().trim();
                    clear.setVisibility(query.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
                    apply();
                }
            });
            search.setOnEditorActionListener((v, id, ev) -> {
                android.view.inputmethod.InputMethodManager im = c.getSystemService(android.view.inputmethod.InputMethodManager.class);
                if (im != null) im.hideSoftInputFromWindow(v.getWindowToken(), 0);
                return true;
            });
            android.widget.LinearLayout.LayoutParams blp = new android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.setMargins(dp(14), dp(12), dp(14), dp(4));
            root.addView(box, blp);

            // Tabs: a row of chips you can swipe sideways.
            chipScroll = new android.widget.HorizontalScrollView(c);
            chipScroll.setHorizontalScrollBarEnabled(false);
            chips = new android.widget.LinearLayout(c);
            chips.setOrientation(android.widget.LinearLayout.HORIZONTAL);
            chips.setPadding(dp(10), dp(6), dp(10), dp(4));
            for (int i = 0; i < tabs.size(); i++) {
                final int at = i;
                android.widget.TextView chip = new android.widget.TextView(c);
                chip.setText(tabs.get(i).getTitle());
                chip.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15);
                chip.setGravity(android.view.Gravity.CENTER);
                chip.setPadding(dp(18), dp(10), dp(18), dp(10));
                chip.setBackground(new OsrsStyle.Bevel(c, false));
                chip.setOnClickListener(v -> showTab(at));
                android.widget.LinearLayout.LayoutParams clp = new android.widget.LinearLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
                clp.setMargins(dp(4), 0, dp(4), 0);
                chips.addView(chip, clp);
            }
            chipScroll.addView(chips);
            root.addView(chipScroll);

            empty = new android.widget.TextView(c);
            empty.setGravity(android.view.Gravity.CENTER);
            OsrsStyle.text(empty, OsrsStyle.DIM);
            empty.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16);
            empty.setPadding(dp(16), dp(32), dp(16), dp(16));
            empty.setVisibility(android.view.View.GONE);
            root.addView(empty);

            root.addView(list, new android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            return root;
        }

        @Override
        public void onViewCreated(@androidx.annotation.NonNull android.view.View view, Bundle savedInstanceState) {
            super.onViewCreated(view, savedInstanceState);
            setDivider(null); // the cards draw their own lines
            setDividerHeight(0);
            getListView().setPadding(0, dp(4), 0, dp(32));
            getListView().setClipToPadding(false);
            getListView().addItemDecoration(new Cards(requireContext()));
            String to = requireActivity().getIntent().getStringExtra(EXTRA_SCROLL_TO);
            tab = Math.max(0, Math.min(tabs.size() - 1,
                    getPreferenceManager().getSharedPreferences().getInt(TAB_PREF, 0)));
            if (to != null && savedInstanceState == null) {
                for (int i = 0; i < tabs.size(); i++)
                    if (tabs.get(i).findPreference(to) != null) tab = i;
            }
            apply();
            if (to != null && savedInstanceState == null)
                getListView().post(() -> scrollToPreference(to));
        }

        private void showTab(int i) {
            tab = i;
            getPreferenceManager().getSharedPreferences().edit().putInt(TAB_PREF, i).apply();
            android.view.View root = getView();
            android.widget.EditText search = root == null ? null : findEditText(root);
            if (!query.isEmpty() && search != null) search.setText(""); // back to plain tabs (calls apply)
            else apply();
            getListView().scrollToPosition(0);
        }

        private static android.widget.EditText findEditText(android.view.View v) {
            if (v instanceof android.widget.EditText) return (android.widget.EditText) v;
            if (v instanceof android.view.ViewGroup)
                for (int i = 0; i < ((android.view.ViewGroup) v).getChildCount(); i++) {
                    android.widget.EditText e = findEditText(((android.view.ViewGroup) v).getChildAt(i));
                    if (e != null) return e;
                }
            return null;
        }

        /**
         * No search: only the chosen tab. Searching: every setting whose title, description or
         * value has all the words, from all tabs, under "Tab · Section" headings.
         */
        private void apply() {
            if (tabs.isEmpty()) return;
            String[] words = query.toLowerCase(java.util.Locale.ROOT).split("\\s+");
            int found = 0;
            for (int t = 0; t < tabs.size(); t++) {
                androidx.preference.PreferenceCategory tc = tabs.get(t);
                boolean any = false;
                for (int i = 0; i < tc.getPreferenceCount(); i++) {
                    Preference sec = tc.getPreference(i);
                    if (!sectionTitles.containsKey(sec)) sectionTitles.put(sec, sec.getTitle());
                    boolean secAny = false;
                    if (sec instanceof androidx.preference.PreferenceGroup) {
                        androidx.preference.PreferenceGroup g = (androidx.preference.PreferenceGroup) sec;
                        for (int k = 0; k < g.getPreferenceCount(); k++) {
                            Preference p = g.getPreference(k);
                            boolean show = query.isEmpty() || matches(p, words);
                            if (p.isVisible() != show) p.setVisible(show);
                            secAny |= show;
                            if (show && !query.isEmpty()) found++;
                        }
                    }
                    sec.setVisible(secAny);
                    sec.setTitle(query.isEmpty() ? sectionTitles.get(sec) : tc.getTitle() + "  ·  " + sectionTitles.get(sec));
                    any |= secAny;
                }
                tc.setVisible(query.isEmpty() ? t == tab : any);
            }
            if (empty != null) {
                empty.setText(getString(R.string.rd_settings_nothing, query));
                empty.setVisibility(!query.isEmpty() && found == 0 ? android.view.View.VISIBLE : android.view.View.GONE);
            }
            paintChips();
        }

        private static boolean matches(Preference p, String[] words) {
            StringBuilder b = new StringBuilder();
            if (p.getTitle() != null) b.append(p.getTitle()).append(' ');
            if (p.getSummary() != null) b.append(p.getSummary()).append(' ');
            if (p.getKey() != null && KEYWORDS.containsKey(p.getKey())) b.append(KEYWORDS.get(p.getKey())).append(' ');
            if (p instanceof androidx.preference.ListPreference && ((androidx.preference.ListPreference) p).getEntries() != null)
                for (CharSequence e : ((androidx.preference.ListPreference) p).getEntries()) b.append(e).append(' ');
            String hay = b.toString().toLowerCase(java.util.Locale.ROOT);
            for (String w : words) if (!w.isEmpty() && !hay.contains(w)) return false;
            return true;
        }

        /** The chosen tab is Old School red; none while searching. */
        private void paintChips() {
            if (chips == null) return;
            for (int i = 0; i < chips.getChildCount(); i++) {
                android.widget.TextView chip = (android.widget.TextView) chips.getChildAt(i);
                boolean on = query.isEmpty() && i == tab;
                ((OsrsStyle.Bevel) chip.getBackground()).set(on ? OsrsStyle.ACTIVE : OsrsStyle.STONE, false);
                OsrsStyle.text(chip, on ? OsrsStyle.YELLOW : OsrsStyle.ORANGE);
                if (on) {
                    final android.view.View v = chip;
                    chipScroll.post(() -> chipScroll.smoothScrollTo(Math.max(0, v.getLeft() - dp(40)), 0));
                }
            }
        }

        /**
         * Each section's settings sit together on a game panel (stone, thin outline and bevel),
         * with carved lines between them, instead of floating on the background.
         */
        static final class Cards extends androidx.recyclerview.widget.RecyclerView.ItemDecoration {
            private final OsrsStyle.Panel panel;
            private final android.graphics.Paint dark = new android.graphics.Paint(), light = new android.graphics.Paint();
            private final float d, l, inset;

            Cards(android.content.Context c) {
                d = c.getResources().getDisplayMetrics().density;
                l = OsrsStyle.line(c);
                inset = 10 * d;
                panel = new OsrsStyle.Panel(c);
                dark.setColor(0xFF1E1913);
                light.setColor(0xFF51473A);
            }

            private static boolean isRow(android.view.View v) {
                Object t = v.getTag();
                return !"rd_cat".equals(t) && !"rd_tab".equals(t);
            }

            @Override
            public void getItemOffsets(@androidx.annotation.NonNull android.graphics.Rect out, @androidx.annotation.NonNull android.view.View v,
                                       @androidx.annotation.NonNull androidx.recyclerview.widget.RecyclerView parent,
                                       @androidx.annotation.NonNull androidx.recyclerview.widget.RecyclerView.State state) {
                if (isRow(v)) out.set(Math.round(inset), 0, Math.round(inset), 0);
            }

            @Override
            public void onDraw(@androidx.annotation.NonNull android.graphics.Canvas c, @androidx.annotation.NonNull androidx.recyclerview.widget.RecyclerView parent,
                               @androidx.annotation.NonNull androidx.recyclerview.widget.RecyclerView.State state) {
                java.util.List<android.view.View> kids = new java.util.ArrayList<>();
                for (int i = 0; i < parent.getChildCount(); i++) kids.add(parent.getChildAt(i));
                kids.sort((x, y) -> Float.compare(x.getTop() + x.getTranslationY(), y.getTop() + y.getTranslationY()));
                int count = parent.getAdapter() == null ? 0 : parent.getAdapter().getItemCount();
                int i = 0;
                while (i < kids.size()) {
                    if (!isRow(kids.get(i))) { i++; continue; }
                    int j = i;
                    while (j + 1 < kids.size() && isRow(kids.get(j + 1))) j++;
                    android.view.View first = kids.get(i), last = kids.get(j);
                    // A panel that goes on off screen keeps going (its edge out of sight).
                    boolean openTop = i == 0 && parent.getChildAdapterPosition(first) > 0;
                    boolean openBottom = j == kids.size() - 1 && parent.getChildAdapterPosition(last) < count - 1;
                    int left = first.getLeft(), right = first.getRight();
                    int top = Math.round(first.getTop() + first.getTranslationY() - (openTop ? 8 * d : 0));
                    int bottom = Math.round(last.getBottom() + last.getTranslationY() + (openBottom ? 8 * d : 0));
                    panel.setBounds(left, top, right, bottom);
                    panel.draw(c);
                    for (int k = i; k < j; k++) {
                        float y = kids.get(k).getBottom() + kids.get(k).getTranslationY();
                        c.drawRect(left + 12 * d, y - l, right - 12 * d, y, dark);
                        c.drawRect(left + 12 * d, y, right - 12 * d, y + l, light);
                    }
                    i = j + 1;
                }
            }
        }

        private int dp(float v) {
            return Math.round(v * getResources().getDisplayMetrics().density);
        }

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            setPreferencesFromResource(R.xml.runedroid_prefs, rootKey);
            spaceOut(getPreferenceScreen());
            tabs.clear();
            for (String k : TABS) {
                androidx.preference.PreferenceCategory t = findPreference(k);
                if (t == null) continue;
                t.setLayoutResource(R.layout.rd_pref_tab); // the tab bar names it
                tabs.add(t);
            }

            androidx.preference.ListPreference heap = findPreference(Settings.HEAP);
            if (heap != null) limitHeapChoices(heap);

            Preference url = findPreference(Settings.ROOTFS_URL);
            if (url != null)
                url.setSummaryProvider(p -> new Settings(requireContext()).rootfsUrl());

            click("rd_jagex_login", () -> startActivity(new Intent(requireContext(), JagexLoginActivity.class)));
            click("rd_import_credentials", () -> pickCredentials.launch(new String[]{"*/*"}));
            click("rd_remove_credentials", () -> {
                File f = new Paths(requireContext()).credentials();
                toast(f.delete() ? R.string.rd_credentials_removed : R.string.rd_credentials_none);
            });
            Preference worldDrag = findPreference(Settings.WORLD_DRAG_CAMERA);
            if (worldDrag != null) worldDrag.setOnPreferenceChangeListener((pref, value) -> {
                // It needs the zones to know where the game world is: they start over their panels.
                if (Boolean.TRUE.equals(value)) new Zones(getPreferenceManager().getSharedPreferences()).enableAll();
                return true;
            });
            Preference sustained = findPreference(Settings.SUSTAINED);
            android.os.PowerManager power = requireContext().getSystemService(android.os.PowerManager.class);
            if (sustained != null && (power == null || !power.isSustainedPerformanceModeSupported())) {
                sustained.setEnabled(false);
                sustained.setSummary(R.string.rd_sustained_unsupported);
            }
            click("rd_zones_help", () -> {
                if (!GameService.running) {
                    toast(R.string.rd_move_start_game);
                    return;
                }
                ControlOverlay.editRequested = true;
                ControlOverlay.zonesRequested = true;
                startActivity(new Intent(requireContext(), com.termux.x11.MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
                requireActivity().finish();
            });
            click("rd_zones_reset", () -> {
                Zones.reset(getPreferenceManager().getSharedPreferences());
                toast(R.string.rd_zones_reset_done);
            });
            click("rd_move_buttons", () -> {
                if (!GameService.running) {
                    toast(R.string.rd_move_start_game);
                    return;
                }
                ControlOverlay.editRequested = true;
                startActivity(new Intent(requireContext(), com.termux.x11.MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
                requireActivity().finish();
            });
            click("rd_backup", () -> createBackup.launch("runedroid-backup-"
                        + new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(new java.util.Date()) + ".zip"));
            click("rd_restore", () -> {
                if (GameService.running) {
                    toast(R.string.rd_stop_first);
                    return;
                }
                if (!new Paths(requireContext()).rootfsInstalled()) {
                    toast(R.string.rd_install_first);
                    return;
                }
                pickBackup.launch(new String[]{"application/zip", "application/x-zip-compressed", "application/octet-stream"});
            });
            click("rd_reinstall_env", () -> startActivity(new Intent(requireContext(), LauncherActivity.class)
                    .putExtra(LauncherActivity.EXTRA_INSTALL_ENV, true)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)));
            click("rd_kb_reset", () -> {
                new Settings(requireContext()).resetKbLayout();
                toast(R.string.rd_kb_reset_done);
            });
            click("rd_reset_positions", () -> {
                ControlOverlay.resetPositions(getPreferenceManager().getSharedPreferences());
                toast(R.string.rd_positions_reset);
            });
            click("rd_battery", () -> {
                android.os.PowerManager pm = requireContext().getSystemService(android.os.PowerManager.class);
                if (pm.isIgnoringBatteryOptimizations(requireContext().getPackageName())) {
                    toast(R.string.rd_battery_already);
                    return;
                }
                startActivity(new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + requireContext().getPackageName())));
            });
            Preference checkNow = findPreference("rd_check_now");
            if (checkNow != null) {
                String sha = BuildConfig.GIT_SHA.length() >= 7 ? " (" + BuildConfig.GIT_SHA.substring(0, 7) + ")" : "";
                checkNow.setSummary(getString(R.string.rd_version_summary, BuildConfig.VERSION_NAME + sha,
                        java.text.DateFormat.getDateTimeInstance().format(new java.util.Date(BuildConfig.BUILD_TIME))));
            }
            click("rd_check_now", this::checkForUpdatesNow);
            click("rd_rl_setup", () -> {
                new Settings(requireContext()).raw().edit().putBoolean(RuneLiteSetup.ASKED, true)
                        .putBoolean(RuneLiteSetup.PENDING, true).apply();
                android.widget.Toast.makeText(requireContext(), R.string.rd_rl_setup_queued, android.widget.Toast.LENGTH_LONG).show();
            });
            click("rd_advanced_display", () -> startActivity(new Intent(requireContext(), LoriePreferences.class)));
        }

        /**
         * Lists only the Java memory sizes this device has room for: up to ~45% of its RAM, the
         * rest stays for Android, the graphics driver and the X server.
         */
        private void limitHeapChoices(androidx.preference.ListPreference heap) {
            android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
            ((android.app.ActivityManager) requireContext().getSystemService(android.content.Context.ACTIVITY_SERVICE))
                    .getMemoryInfo(mi);
            long maxMb = Math.max(1024, mi.totalMem / (1024 * 1024) * 45 / 100);
            CharSequence[] names = heap.getEntries(), values = heap.getEntryValues();
            java.util.List<CharSequence> keepNames = new java.util.ArrayList<>(), keepValues = new java.util.ArrayList<>();
            String current = heap.getValue();
            for (int i = 0; i < values.length; i++) {
                String v = values[i].toString();
                long mb;
                try { mb = Long.parseLong(v.substring(0, v.length() - 1)); } catch (NumberFormatException e) { continue; }
                if (mb <= maxMb || v.equals(current)) {
                    keepNames.add(names[i]);
                    keepValues.add(values[i]);
                }
            }
            heap.setEntries(keepNames.toArray(new CharSequence[0]));
            heap.setEntryValues(keepValues.toArray(new CharSequence[0]));
        }

        private void checkForUpdatesNow() {
            android.content.Context ctx = requireContext();
            Settings s = new Settings(ctx);
            if (UpdateChecker.repo(s) == null) {
                toast(R.string.rd_update_no_repo);
                return;
            }
            Toast.makeText(ctx, R.string.rd_update_checking, Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                UpdateChecker.Result r = UpdateChecker.check(s, new Paths(ctx));
                if (getActivity() == null) return;
                requireActivity().runOnUiThread(() -> showResult(r));
            }, "runedroid-update-check").start();
        }

        private void showResult(UpdateChecker.Result r) {
            if (getActivity() == null) return;
            androidx.appcompat.app.AlertDialog.Builder b = new androidx.appcompat.app.AlertDialog.Builder(requireContext());
            if (r == null) {
                b.setMessage(R.string.rd_update_failed).setPositiveButton(android.R.string.ok, null);
            } else if (r.apkUrl != null) {
                b.setMessage(r.envNewer ? R.string.rd_update_both : R.string.rd_update_app_available)
                        .setPositiveButton(R.string.rd_update, (d, w) -> downloadAndInstall(r.apkUrl))
                        .setNegativeButton(R.string.rd_later, null);
            } else if (r.envNewer) {
                b.setMessage(R.string.rd_update_env_available)
                        .setPositiveButton(R.string.rd_update, (d, w) -> startActivity(
                                new Intent(requireContext(), LauncherActivity.class)
                                        .putExtra(LauncherActivity.EXTRA_INSTALL_ENV, true)
                                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)))
                        .setNegativeButton(R.string.rd_later, null);
            } else {
                b.setMessage(R.string.rd_up_to_date).setPositiveButton(android.R.string.ok, null);
            }
            b.show();
        }

        private void downloadAndInstall(String url) {
            android.app.Activity act = requireActivity();
            Toast.makeText(act, R.string.rd_update_downloading, Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                try {
                    java.io.File apk = UpdateChecker.downloadApk(act, url);
                    act.runOnUiThread(() -> UpdateChecker.install(act, apk));
                } catch (Exception e) {
                    act.runOnUiThread(() -> Toast.makeText(act, getString(R.string.rd_install_failed, e.getMessage()),
                            Toast.LENGTH_LONG).show());
                }
            }, "runedroid-apk-download").start();
        }

        private void click(String key, Runnable r) {
            Preference p = findPreference(key);
            if (p != null)
                p.setOnPreferenceClickListener(x -> { r.run(); return true; });
        }

        /** Zips ~/.runelite into the file the user picked (off the main thread). */
        private void writeBackup(Uri uri) {
            if (uri == null) return;
            android.content.Context ctx = requireContext().getApplicationContext();
            File home = new Paths(ctx).runeliteHome();
            Toast.makeText(ctx, R.string.rd_backup_working, Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                String msg;
                boolean ok = false;
                try (OutputStream o = ctx.getContentResolver().openOutputStream(uri)) {
                    if (o == null) throw new java.io.IOException("can't write to that file");
                    RuneLiteBackup.Result r = RuneLiteBackup.write(home,
                            androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx), o);
                    msg = ctx.getString(R.string.rd_backup_done, r.files,
                            android.text.format.Formatter.formatShortFileSize(ctx, r.bytes));
                    ok = true;
                } catch (Exception e) {
                    msg = ctx.getString(R.string.rd_backup_failed, e.getMessage());
                }
                if (!ok) {
                    // Don't leave a broken zip behind.
                    try { android.provider.DocumentsContract.deleteDocument(ctx.getContentResolver(), uri); } catch (Exception ignored) {}
                }
                String m = msg;
                ui.post(() -> Toast.makeText(ctx, m, Toast.LENGTH_LONG).show());
            }, "runedroid-backup").start();
        }

        private void confirmRestore(Uri uri) {
            if (uri == null || getActivity() == null) return;
            new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                    .setTitle(R.string.rd_restore_title)
                    .setMessage(R.string.rd_restore_confirm)
                    .setPositiveButton(R.string.rd_restore, (d, w) -> restoreBackup(uri))
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        }

        /** Unpacks a backup (or a PC's .runelite zip) into ~/.runelite (off the main thread). */
        private void restoreBackup(Uri uri) {
            android.content.Context ctx = requireContext().getApplicationContext();
            if (GameService.running) {
                Toast.makeText(ctx, R.string.rd_stop_first, Toast.LENGTH_SHORT).show();
                return;
            }
            File home = new Paths(ctx).runeliteHome();
            Toast.makeText(ctx, R.string.rd_restore_working, Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                String msg;
                try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new java.io.IOException("can't open that file");
                    //noinspection ResultOfMethodCallIgnored
                    home.mkdirs();
                    RuneLiteBackup.Result r = RuneLiteBackup.restore(home,
                            androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx), in);
                    msg = r.appSettings > 0 ? ctx.getString(R.string.rd_restore_done_all, r.files)
                            : ctx.getString(R.string.rd_restore_done, r.files);
                    // Show the restored values on this screen.
                    if (r.appSettings > 0) ui.post(() -> { if (getActivity() != null) getActivity().recreate(); });
                } catch (Exception e) {
                    msg = ctx.getString(R.string.rd_restore_failed, e.getMessage());
                }
                String m = msg;
                ui.post(() -> Toast.makeText(ctx, m, Toast.LENGTH_LONG).show());
            }, "runedroid-restore").start();
        }

        private void importCredentials(Uri uri) {
            if (uri == null) return;
            Paths paths = new Paths(requireContext());
            if (!paths.rootfsInstalled()) {
                toast(R.string.rd_install_first);
                return;
            }
            File out = paths.credentials();
            //noinspection ResultOfMethodCallIgnored
            out.getParentFile().mkdirs();
            try (InputStream in = requireContext().getContentResolver().openInputStream(uri);
                 OutputStream o = new FileOutputStream(out)) {
                if (in == null) throw new java.io.IOException("can't open file");
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
                toast(R.string.rd_credentials_imported);
            } catch (Exception e) {
                Toast.makeText(requireContext(), getString(R.string.rd_credentials_failed, e.getMessage()), Toast.LENGTH_LONG).show();
            }
        }

        private void toast(int res) {
            Toast.makeText(requireContext(), res, Toast.LENGTH_SHORT).show();
        }
    }
}
