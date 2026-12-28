package com.jdkshen.aijspro.model.explorer;

import android.content.Context;
import android.content.res.AssetManager;

import com.stardust.autojs.project.ProjectConfig;
import com.stardust.pio.PFile;

import com.jdkshen.aijspro.Pref;
import com.jdkshen.aijspro.model.sample.SampleFiles;
import com.jdkshen.aijspro.model.sample.SampleFileWriter;
import com.jdkshen.aijspro.model.script.ScriptFile;
import com.jdkshen.aijspro.model.script.ScriptRepository;

import java.io.File;
import java.io.FileFilter;
import java.io.IOException;
import java.io.InputStream;

import io.reactivex.Observable;
import io.reactivex.Single;
import io.reactivex.schedulers.Schedulers;

public class WorkspaceFileProvider extends ExplorerFileProvider {

    private static final String SAMPLE_PATH = "sample";

    private final PFile mSampleDir;
    private final AssetManager mAssetManager;
    private final Context mContext;

    public WorkspaceFileProvider(Context context, FileFilter fileFilter) {
        super(fileFilter);
        mContext = context;
        mAssetManager = context.getAssets();
        mSampleDir = new PFile(context.getFilesDir(), SAMPLE_PATH);
    }

    @Override
    public Single<? extends ExplorerPage> getExplorerPage(ExplorerPage page) {
        ExplorerPage parent = page.getParent();
        String path = page.getPath();
        return listFiles(new PFile(path))
                .collectInto(createExplorerPage(path, parent), (p, file) -> {
                    if (file.isDirectory()) {
                        ProjectConfig projectConfig = ProjectConfig.fromProjectDir(file.getPath());
                        if (projectConfig != null) {
                            p.addChild(new ExplorerProjectPage(file, parent, projectConfig));
                            return;
                        }
                        if (inSampleDir(file)) {
                            p.addChild(new ExplorerSamplePage(file, p));
                        } else {
                            p.addChild(new ExplorerDirPage(file, p));
                        }
                    } else {
                        if (inSampleDir(file)) {
                            p.addChild(new ExplorerSampleItem(file, p));
                        } else {
                            p.addChild(new ExplorerFileItem(file, p));
                        }
                    }
                })
                .subscribeOn(Schedulers.io());
    }

    private boolean inSampleDir(PFile file) {
        return file.equals(mSampleDir) || file.getPath().startsWith(mSampleDir.getPath() + File.separator);
    }

    @Override
    protected Observable<PFile> listFiles(PFile directory) {
        if (inSampleDir(directory)) {
            return listSamples(directory);
        }
        return super.listFiles(directory);
    }

    private Observable<PFile> listSamples(PFile directory) {
        String pathOfSample;
        if (directory.equals(mSampleDir)) {
            pathOfSample = "";
        } else {
            pathOfSample = directory.getPath().substring(mSampleDir.getPath().length());
        }
        String pathOfAsset = SAMPLE_PATH + pathOfSample;
        return Observable.just(pathOfAsset)
                .flatMap(path -> Observable.fromArray(mAssetManager.list(path)))
                .map(child -> {
                    PFile file = new PFile(new File(directory, child).getPath());
                    if (file.exists()) {
                        return file;
                    }
                    String asset = pathOfAsset + "/" + child;
                    String[] children = mAssetManager.list(asset);
                    if (children != null && children.length > 0) {
                        if (!file.mkdirs() && !file.isDirectory()) {
                            throw new IOException("无法创建示例目录：" + file);
                        }
                    } else {
                        try (InputStream stream = mAssetManager.open(asset)) {
                            SampleFileWriter.write(file, stream, false);
                        }
                    }
                    return file;
                });
    }

    public Observable<ScriptFile> resetSample(ScriptFile file) {
        return Observable.fromCallable(() -> {
            if (file.getCanonicalFile().equals(mSampleDir.getCanonicalFile())) {
                throw new IOException("请选择要重置的示例");
            }
            SampleFiles.restore(mContext, file);
            return file;
        })
                .subscribeOn(Schedulers.io());
    }

    /**
     * 「重置所有示例」：把 APK 内置的整棵 sample/ 目录写回示例文件夹（同名文件直接覆盖），
     * 返回重置后的 .js 文件数量。没有同名内置资源的本地文件会保留。
     */
    public Observable<Integer> resetAllSamples() {
        return Observable.fromCallable(() -> {
            SampleFiles.restore(mContext, mSampleDir);
            return countScriptFiles(mSampleDir);
        })
                .subscribeOn(Schedulers.io());
    }

    private static int countScriptFiles(File dir) {
        // 旧实现语义：递归、目录不计、只数 .js（大小写不敏感）；枚举收进 ScriptRepository。
        return ScriptRepository.countRecursively(dir,
                (directory, name) -> name.toLowerCase(java.util.Locale.ROOT).endsWith(".js"));
    }

    @Override
    protected ExplorerDirPage createExplorerPage(String path, ExplorerPage parent) {
        ExplorerDirPage page = super.createExplorerPage(path, parent);
        if (new File(path).equals(new File(Pref.getScriptDirPath()))) {
            page.addChild(ExplorerSamplePage.createRoot(mSampleDir));
        }
        return page;
    }
}
