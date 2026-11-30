package io.bandorilove.lovepet;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class WorkshopActivity extends Activity {
    private final ExecutorService requests = Executors.newFixedThreadPool(WorkshopCatalog.LIBRARIES.size() * 2);
    private final Map<String, List<WorkshopCatalog.Model>> catalog = new HashMap<>();
    private volatile Map<String, WorkshopCatalog.Model> visibleThumbnails = Map.of();
    private final Map<String, Map<String, String>> thumbnailIndexes = new HashMap<>();
    private volatile byte[] renderedCatalog = new byte[0];
    private WorkshopThumbnail thumbnails;
    private WebView browser;
    private EditText query;
    private ProgressBar progress;
    private View error;
    private String library = "";
    private String search = "";
    private int page = 1;
    private int fetching;
    private int refreshFailures;
    private int refreshGeneration;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setContentView(R.layout.workshop_activity);
        View root = findViewById(R.id.workshop_root);
        applyTheme(root);
        getWindow().setDecorFitsSystemWindows(false);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            WindowInsetsController controller = view.getWindowInsetsController();
            if (controller != null) {
                int appearance = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(appearance, appearance);
            }
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        root.requestApplyInsets();
        browser = findViewById(R.id.workshop_browser);
        query = findViewById(R.id.workshop_query);
        progress = findViewById(R.id.workshop_progress);
        error = findViewById(R.id.workshop_error);
        thumbnails = new WorkshopThumbnail(getCacheDir());
        configureBrowser();
        if (saved != null) {
            library = saved.getString("library", "");
            search = saved.getString("search", "");
            page = Math.max(1, saved.getInt("page", 1));
        }

        findViewById(R.id.workshop_back).setOnClickListener(view -> finish());
        findViewById(R.id.workshop_github).setOnClickListener(view -> openShowcase());
        findViewById(R.id.workshop_search).setOnClickListener(view -> search());
        findViewById(R.id.workshop_retry).setOnClickListener(view -> loadCatalog());
        findViewById(R.id.workshop_import).setOnClickListener(view -> {
            setResult(RESULT_OK);
            finish();
        });
        query.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            search();
            return true;
        });
        root.setFocusableInTouchMode(true);
        root.requestFocus();
        loadCatalog();
    }

    private void applyTheme(View root) {
        AppTheme theme = new AppTheme(this);
        root.setBackgroundColor(theme.surface);
        int[] text = {R.id.workshop_title, R.id.workshop_back, R.id.workshop_github, R.id.workshop_search,
                R.id.workshop_error_text, R.id.workshop_retry};
        for (int id : text) ((TextView) findViewById(id)).setTextColor(theme.ink);
        EditText searchField = findViewById(R.id.workshop_query);
        searchField.setTextColor(theme.ink);
        searchField.setHintTextColor(theme.muted);
        StateListDrawable searchStates = new StateListDrawable();
        searchStates.addState(new int[]{android.R.attr.state_focused}, theme.rounded(theme.wash, theme.accent, 13));
        searchStates.addState(new int[0], theme.rounded(theme.wash, theme.line, 13));
        searchField.setBackground(searchStates);
        int searchPadding = theme.dp(13);
        searchField.setPaddingRelative(searchPadding, 0, searchPadding, 0);
        ((Button) findViewById(R.id.workshop_search)).setTextColor(theme.accent);
        theme.button(findViewById(R.id.workshop_import), true);
        ((ProgressBar) findViewById(R.id.workshop_progress)).setIndeterminateTintList(ColorStateList.valueOf(theme.accent));
    }

    private void configureBrowser() {
        browser.setBackgroundColor(new AppTheme(this).surface);
        WebSettings settings = browser.getSettings();
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setJavaScriptEnabled(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        browser.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri url = request.getUrl();
                String path = url.getPath();
                if (request.isForMainFrame() && WorkshopCatalog.ORIGIN.equals(url.toString())) {
                    return new WebResourceResponse("text/html", "UTF-8", 200, "OK",
                            Map.of("Cache-Control", "no-store"), new ByteArrayInputStream(renderedCatalog));
                }
                if ("https".equals(url.getScheme()) && "workshop.luvpet.invalid".equals(url.getHost())
                        && path != null && path.startsWith("/thumb/")) {
                    if ("/thumb/placeholder.svg".equals(path)) return WorkshopThumbnail.placeholder(getAssets());
                    WorkshopCatalog.Model model = visibleThumbnails.get(url.getLastPathSegment());
                    return thumbnails.load(model, url.getQueryParameter("v"));
                }
                return super.shouldInterceptRequest(view, request);
            }

            @Override public void onPageFinished(WebView view, String url) {
                if (WorkshopCatalog.ORIGIN.equals(url)) refreshThumbnails();
            }

            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (!request.isForMainFrame()) return false;
                Uri url = request.getUrl();
                if (request.hasGesture() && WorkshopCatalog.ORIGIN.equals(view.getUrl())
                        && "https".equals(url.getScheme()) && "workshop.luvpet.invalid".equals(url.getHost())) {
                    view.post(() -> {
                        if (!isFinishing() && !isDestroyed()) handleCatalogLink(url);
                    });
                }
                return true;
            }
        });
    }

    private void loadCatalog() {
        if (fetching > 0) return;
        int generation = ++refreshGeneration;
        fetching = WorkshopCatalog.LIBRARIES.size();
        refreshFailures = 0;
        progress.setVisibility(catalog.isEmpty() ? View.VISIBLE : View.INVISIBLE);
        error.setVisibility(View.GONE);
        File cacheDir = getCacheDir();
        requests.execute(() -> {
            Map<String, List<WorkshopCatalog.Model>> cached = new HashMap<>();
            Map<String, WorkshopThumbnail.Index> indexes = new HashMap<>();
            for (String source : WorkshopCatalog.LIBRARIES) {
                List<WorkshopCatalog.Model> models = WorkshopCatalog.cached(cacheDir, source);
                if (!models.isEmpty()) cached.put(source, models);
                indexes.put(source, thumbnails.cachedIndex(source));
            }
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                indexes.forEach((source, index) -> thumbnailIndexes.putIfAbsent(source, index.revisions));
                if (catalog.isEmpty() && !cached.isEmpty()) {
                    catalog.putAll(cached);
                    showCatalog();
                }
                for (String source : WorkshopCatalog.LIBRARIES) {
                    requests.execute(() -> {
                        WorkshopThumbnail.Index index = thumbnails.fetchIndex(source, indexes.get(source));
                        runOnUiThread(() -> {
                            if (isDestroyed() || isFinishing() || generation != refreshGeneration) return;
                            if (!index.revisions.equals(thumbnailIndexes.put(source, index.revisions))) {
                                refreshThumbnails();
                            }
                        });
                    });
                    refreshCatalog(cacheDir, source);
                }
            });
        });
    }

    private void refreshCatalog(File cacheDir, String source) {
        requests.execute(() -> {
            List<WorkshopCatalog.Model> result;
            try {
                result = WorkshopCatalog.fetch(cacheDir, source);
            } catch (IOException | JSONException | RuntimeException unavailable) {
                Log.w("LuvPet", "Could not load " + source + " workshop catalog", unavailable);
                result = null;
            }
            List<WorkshopCatalog.Model> loaded = result;
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                if (loaded != null) catalog.put(source, loaded);
                else refreshFailures++;
                if (--fetching == 0) showCatalog();
            });
        });
    }

    private void refreshThumbnails() {
        if (!WorkshopCatalog.ORIGIN.equals(browser.getUrl())) return;
        Map<String, String> sources = new HashMap<>();
        visibleThumbnails.forEach((name, model) -> {
            String revision = thumbnailIndexes.getOrDefault(model.library, Map.of()).get(model.id);
            if (revision != null) sources.put(model.key, "thumb/" + name + "?v=" + revision);
        });
        browser.evaluateJavascript("(() => { const sources = " + new JSONObject(sources)
                + "; for (const image of document.querySelectorAll('img[data-thumbnail]')) {"
                + " const src = sources[image.dataset.thumbnail] || null;"
                + " if (src === image.getAttribute('src')) continue;"
                + " if (src) image.setAttribute('src', src); else image.removeAttribute('src');"
                + " } })()", null);
    }

    private void search() {
        search = query.getText().toString().trim();
        page = 1;
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(query.getWindowToken(), 0);
        query.clearFocus();
        if (fetching == 0 || !catalog.isEmpty()) showCatalog();
    }

    private void updateCatalogStatus() {
        progress.setVisibility(fetching > 0 && catalog.isEmpty() ? View.VISIBLE : View.INVISIBLE);
        boolean unavailable = fetching == 0 && (refreshFailures > 0 || catalog.size() < WorkshopCatalog.LIBRARIES.size());
        if (unavailable) {
            TextView message = findViewById(R.id.workshop_error_text);
            message.setText(catalog.isEmpty() ? R.string.workshop_load_failed : R.string.workshop_refresh_failed);
        }
        error.setVisibility(unavailable ? View.VISIBLE : View.GONE);
    }

    private void showCatalog() {
        updateCatalogStatus();
        List<WorkshopCatalog.Model> results = WorkshopCatalog.filter(catalog, library, search);
        page = Math.min(page, Math.max(1, (results.size() + WorkshopCatalog.PAGE_SIZE - 1) / WorkshopCatalog.PAGE_SIZE));
        Map<String, WorkshopCatalog.Model> images = new HashMap<>();
        int start = (page - 1) * WorkshopCatalog.PAGE_SIZE;
        for (WorkshopCatalog.Model model : results.subList(start, Math.min(start + WorkshopCatalog.PAGE_SIZE, results.size()))) {
            images.put(model.key + ".webp", model);
        }
        try {
            byte[] document = WorkshopCatalog.render(this, results, library, page).getBytes(StandardCharsets.UTF_8);
            if (!Arrays.equals(renderedCatalog, document)) {
                visibleThumbnails = Map.copyOf(images);
                renderedCatalog = document;
                browser.loadUrl(WorkshopCatalog.ORIGIN);
            }
        } catch (IOException unavailable) {
            error.setVisibility(View.VISIBLE);
        }
    }

    private void handleCatalogLink(Uri url) {
        switch (String.valueOf(url.getPath())) {
            case "/library":
                String name = url.getQueryParameter("name");
                if (name != null && (name.isEmpty() || WorkshopCatalog.LIBRARIES.contains(name))) {
                    library = name;
                    page = 1;
                    showCatalog();
                }
                break;
            case "/page":
                String number = url.getQueryParameter("p");
                if (number != null && number.matches("[1-9][0-9]{0,2}")) {
                    page = Integer.parseInt(number);
                    showCatalog();
                }
                break;
            case "/detail":
            case "/download":
                String key = url.getQueryParameter("id");
                for (WorkshopCatalog.Model model : WorkshopCatalog.filter(catalog, library, search)) {
                    if (!model.key.equals(key)) continue;
                    if ("/download".equals(url.getPath())) download(model);
                    else openExternal(model.detail);
                    return;
                }
                break;
        }
    }

    private void download(WorkshopCatalog.Model model) {
        try {
            WorkshopDownload.enqueue(this, model);
            finish();
        } catch (IOException | RuntimeException unavailable) {
            new AppTheme(this).showPrompt(this, getText(R.string.workshop_download_title),
                    getText(R.string.workshop_download_failed),
                    new CharSequence[]{getText(R.string.workshop_retry), getText(android.R.string.cancel)}, 0,
                    choice -> { if (choice == 0) download(model); });
        }
    }

    private void openShowcase() {
        if (!library.isEmpty()) {
            openExternal(WorkshopCatalog.showcase(library));
            return;
        }
        String[] sources = WorkshopCatalog.LIBRARIES.toArray(new String[0]);
        new AppTheme(this).showPrompt(this, getText(R.string.workshop_github), null, sources, -1,
                choice -> openExternal(WorkshopCatalog.showcase(sources[choice])));
    }

    private void openExternal(Uri uri) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            Toast.makeText(this, R.string.workshop_no_browser, Toast.LENGTH_SHORT).show();
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("library", library);
        state.putString("search", search);
        state.putInt("page", page);
    }

    @Override protected void onDestroy() {
        requests.shutdownNow();
        ((android.view.ViewGroup) browser.getParent()).removeView(browser);
        browser.destroy();
        super.onDestroy();
    }
}
