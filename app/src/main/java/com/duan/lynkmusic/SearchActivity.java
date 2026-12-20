package com.duan.lynkmusic;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 独立搜索页。
 *
 * 之所以单开一个 Activity：主界面是纯 Canvas 自绘的 View，
 * 不是 TextView 子类，输入法（搜狗）拒绝把字符送进去，
 * 表现为「光标在、键盘弹、但打不进字」。原生 EditText 才能可靠接输入。
 *
 * 结果展示：ListView + 自定义 Adapter，每行带「下载」按钮。
 */
public final class SearchActivity extends Activity {

    private EditText input;
    private ListView list;
    private TextView status;

    private OnlineSearch search;
    private final List<OnlineTrack> results = new ArrayList<>();
    private ResultAdapter adapter;

    private boolean busy;
    private final Handler handler = new Handler();
    private final java.util.concurrent.ExecutorService worker =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private Downloader downloader;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        // 与主界面一致：不让键盘上推窗口
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        setContentView(R.layout.activity_search);

        input = findViewById(R.id.search_input);
        list = findViewById(R.id.results);
        status = findViewById(R.id.status);

        adapter = new ResultAdapter();
        list.setAdapter(adapter);

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        Button btnSearch = findViewById(R.id.btn_search);
        btnSearch.setOnClickListener(v -> doSearch());

        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                doSearch();
                return true;
            }
            return false;
        });

        // 进入即聚焦并弹键盘
        input.requestFocus();
        input.postDelayed(() -> {
            InputMethodManager imm = (InputMethodManager)
                    getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
        }, 120);

        list.setOnItemClickListener((parent, view, position, id) -> download(results.get(position)));
    }

    private void doSearch() {
        String keyword = input.getText().toString().trim();
        if (keyword.length() == 0) {
            // 空关键词不请求，仅提示
            status.setText("请输入关键词");
            return;
        }
        if (busy) return;
        busy = true;
        results.clear();
        adapter.notifyDataSetChanged();
        status.setText("正在搜索…");

        final Settings settings = new Settings(this);
        search = new OnlineSearch();
        search.setSettings(settings);
        final OnlineSearch current = search;
        worker.execute(() -> current.search(keyword, new OnlineSearch.Callback() {
            @Override public void onItem(final OnlineTrack track) {
                handler.post(() -> {
                    results.add(track);
                    adapter.notifyDataSetChanged();
                    status.setText("已找到 " + results.size() + " 首");
                });
            }

            @Override public void onDone(final int total, final String error) {
                handler.post(() -> {
                    busy = false;
                    if (error != null && error.length() > 0) {
                        status.setText(error);
                    } else if (total == 0) {
                        status.setText("没有找到可下载的结果");
                    } else {
                        status.setText("共 " + total + " 首  ·  点击条目下载");
                    }
                });
            }
        }));
    }

    private void download(final OnlineTrack track) {
        if (!track.hasDirectUrl()) {
            status.setText("该条目没有可用直链");
            return;
        }
        final Settings settings = new Settings(this);
        downloader = new Downloader();
        downloader.setScanAfterDownload(settings.scanAfterDownload());
        downloader.setOverwrite(settings.overwriteExisting());
        final Downloader current = downloader;

        status.setText("开始下载：" + track.songName);
        worker.execute(() -> current.download(getApplicationContext(), track,
                new Downloader.Callback() {
                    @Override public void onProgress(final long done, final long total) {
                        handler.post(() -> {
                            String pct = total > 0 ? (done * 100 / total) + "%"
                                    : Downloader.humanSize(done);
                            status.setText("下载中 " + pct + "  ·  " + track.songName);
                        });
                    }

                    @Override public void onDone(final java.io.File file, final String error) {
                        handler.post(() -> {
                            if (error != null && error.length() > 0) {
                                status.setText("下载失败：" + error);
                            } else if (file != null) {
                                status.setText("已保存到 Download/Music：" + file.getName());
                            }
                        });
                    }
                }));
    }

    @Override protected void onDestroy() {
        if (search != null) search.cancel();
        if (downloader != null) downloader.cancel();
        worker.shutdownNow();
        super.onDestroy();
    }

    // ------------------------------------------------------------------
    // 列表适配器
    // ------------------------------------------------------------------
    private final class ResultAdapter extends BaseAdapter {
        @Override public int getCount() { return results.size(); }

        @Override public Object getItem(int position) { return results.get(position); }

        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            View row = convertView;
            if (row == null) {
                row = LayoutInflater.from(SearchActivity.this)
                        .inflate(R.layout.item_search_result, parent, false);
            }
            OnlineTrack t = results.get(position);
            TextView title = row.findViewById(R.id.item_title);
            TextView sub = row.findViewById(R.id.item_sub);
            TextView size = row.findViewById(R.id.item_size);

            title.setText(t.songName);
            String s = t.singers;
            if (!TextUtils.isEmpty(t.album) && !"未知专辑".equals(t.album)) {
                s = s + "  ·  " + t.album;
            }
            sub.setText(s);
            size.setText(t.fileSize.isEmpty() ? "下载" : t.fileSize);
            return row;
        }
    }
}
