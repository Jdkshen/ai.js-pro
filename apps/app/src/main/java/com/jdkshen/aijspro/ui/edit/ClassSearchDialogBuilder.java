package com.jdkshen.aijspro.ui.edit;

import android.content.Context;
import android.os.Handler;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import com.afollestad.materialdialogs.MaterialDialog;

import com.jdkshen.aijspro.R;
import com.jdkshen.aijspro.model.indices.AndroidClassIndices;
import com.jdkshen.aijspro.model.indices.ClassSearchingItem;
import com.jdkshen.aijspro.theme.dialog.ThemeColorMaterialDialogBuilder;
import com.jdkshen.aijspro.ui.widget.AutoAdapter;
import com.jdkshen.aijspro.ui.widget.BindableViewHolder;
import com.jdkshen.aijspro.ui.widget.SimpleTextWatcher;

import io.reactivex.android.schedulers.AndroidSchedulers;
import io.reactivex.disposables.Disposable;
import me.zhanghai.android.materialprogressbar.MaterialProgressBar;

public class ClassSearchDialogBuilder extends ThemeColorMaterialDialogBuilder {

    public interface OnItemClickListener {
        void onItemClick(MaterialDialog dialog, ClassSearchingItem item, int position);
    }

    private AutoAdapter<ClassSearchingItem> mResultListAdapter;
    private MaterialProgressBar mProgressBar;
    private EditText mKeywords;
    private OnItemClickListener mOnItemClickListener;
    private int mSearchId = 0;
    private Disposable mPendingSearch;
    private final Handler mHandler;
    private MaterialDialog mDialog;


    public ClassSearchDialogBuilder(@NonNull Context context) {
        super(new ContextThemeWrapper(context, R.style.AppTheme));
        mHandler = new Handler();
        initViews(getContext());
        AndroidClassIndices.getInstance(getContext());
    }

    public ClassSearchDialogBuilder setQuery(String text) {
        mKeywords.setText(text);
        return this;
    }

    public ClassSearchDialogBuilder itemClick(OnItemClickListener listener) {
        mOnItemClickListener = listener;
        return this;
    }

    private void initViews(Context context) {
        View view = View.inflate(context, R.layout.dialog_class_search, null);
        customView(view, true);
        mKeywords = view.findViewById(R.id.keywords);
        view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}

            @Override public void onViewDetachedFromWindow(View v) {
                mHandler.removeCallbacksAndMessages(null);
                ++mSearchId;
                if (mPendingSearch != null) mPendingSearch.dispose();
            }
        });
        mKeywords.addTextChangedListener(new SimpleTextWatcher(this::postSearch));
        mProgressBar = view.findViewById(R.id.progress_bar);
        initResultList(view, context);
    }

    private void initResultList(View view, Context context) {
        RecyclerView resultList = view.findViewById(R.id.result_list);
        resultList.setLayoutManager(new LinearLayoutManager(context));
        mResultListAdapter = new AutoAdapter<>(ClassSearchingItemViewHolder::new,
                R.layout.item_class_searching_result_list);
        resultList.setAdapter(mResultListAdapter);
    }

    @Override
    public MaterialDialog build() {
        mDialog = super.build();
        return mDialog;
    }

    private void postSearch(CharSequence s) {
        if (mPendingSearch != null) mPendingSearch.dispose();
        mHandler.removeCallbacksAndMessages(null);
        String keywords = s.toString();
        int searchId = ++mSearchId;
        mHandler.postDelayed(() -> {
            if (searchId == mSearchId) {
                search(keywords, searchId);
            }
        }, 300);
    }

    private void search(String keywords, int searchId) {
        mResultListAdapter.removeAll();
        mProgressBar.setVisibility(View.VISIBLE);
        mPendingSearch = AndroidClassIndices.getInstance(getContext())
                .search(keywords)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    if (searchId != mSearchId) return;
                    mResultListAdapter.setData(result);
                    mProgressBar.setVisibility(View.GONE);
                }, t -> {
                    if (searchId != mSearchId) return;
                    t.printStackTrace();
                    mProgressBar.setVisibility(View.GONE);
                    Toast.makeText(context, t.getMessage(), Toast.LENGTH_LONG).show();
                });
    }

    private class ClassSearchingItemViewHolder extends BindableViewHolder<ClassSearchingItem> {

        private final TextView mLabel;

        ClassSearchingItemViewHolder(View itemView) {
            super(itemView);
            mLabel = itemView.findViewById(R.id.label);
            itemView.setOnClickListener(v -> {
                int pos = getAdapterPosition();
                if (pos >= 0 && pos < mResultListAdapter.getItemCount() && mOnItemClickListener != null) {
                    mOnItemClickListener.onItemClick(mDialog, mResultListAdapter.get(pos), pos);
                }
            });
        }

        @Override
        public void bind(ClassSearchingItem data, int position) {
            mLabel.setText(data.getLabel());
        }
    }

}
