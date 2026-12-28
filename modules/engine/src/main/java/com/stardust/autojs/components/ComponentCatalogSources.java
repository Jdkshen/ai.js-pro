package com.stardust.autojs.components;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Bounded parallel catalog lookup. Each attachment keeps its own source, size and digest. */
public final class ComponentCatalogSources {
    public static final int CONNECT_TIMEOUT_MS=2500;
    public static final int READ_TIMEOUT_MS=3500;
    public static final long QUERY_BUDGET_MS=6500;

    public interface Fetcher {
        ComponentDownloader.Catalog fetch(String url,int connectTimeoutMs,int readTimeoutMs);
    }

    public static final class Candidate {
        public final String catalogUrl;
        public final String kind;
        public final ComponentDownloader.Catalog.Entry entry;
        final ComponentDownloader.Catalog catalog;
        private final int priority;
        Candidate(String url,String defaultUrl,ComponentDownloader.Catalog.Entry entry,int priority,ComponentDownloader.Catalog catalog) {
            catalogUrl=url; kind=url.equals(defaultUrl)?"default":"custom";this.entry=entry;this.priority=priority;
            this.catalog = catalog;
        }
        public String attachmentUrl() { return entry.resolvedUrl(ComponentDownloader.baseUrlOf(catalogUrl)); }
        public List<String> attachmentUrls() { return entry.resolvedDownloadUrls(ComponentDownloader.baseUrlOf(catalogUrl)); }
    }

    public static final class Search {
        public final List<Candidate> candidates;
        public final List<String> warnings;
        public final String error;
        Search(List<Candidate> candidates,List<String> warnings,String error) {
            this.candidates=Collections.unmodifiableList(new ArrayList<>(candidates));
            this.warnings=Collections.unmodifiableList(new ArrayList<>(warnings));this.error=error;
        }
    }

    private static final class Loaded {
        final String url;
        final int priority;
        final ComponentDownloader.Catalog catalog;
        final String error;
        Loaded(String url,int priority,ComponentDownloader.Catalog catalog,String error) {
            this.url=url;this.priority=priority;this.catalog=catalog;this.error=error;
        }
    }

    private ComponentCatalogSources() { }

    /** Configuration discovery is pure: reading the source list never starts network work. */
    public static List<String> urls(String configured,String defaultUrl) {
        Set<String> result=new LinkedHashSet<>();
        if(configured!=null&&!configured.trim().isEmpty()) result.add(configured.trim());
        if(defaultUrl!=null&&!defaultUrl.trim().isEmpty()) result.add(defaultUrl.trim());
        return Collections.unmodifiableList(new ArrayList<>(result));
    }

    public static Search query(String configured,String defaultUrl,String id,String abi,int appVersion,Fetcher fetcher) {
        return query(configured,defaultUrl,id,abi,appVersion,fetcher,QUERY_BUDGET_MS);
    }

    static Search query(String configured,String defaultUrl,String id,String abi,int appVersion,Fetcher fetcher,long budgetMs) {
        return query(configured,defaultUrl,id,abi,appVersion,fetcher,budgetMs,false);
    }

    static Search query(String configured,String defaultUrl,String id,String abi,int appVersion,Fetcher fetcher,
                        long budgetMs,boolean preferSigned) {
        List<String> urls=urls(configured,defaultUrl), warnings=new ArrayList<>();
        if(urls.isEmpty()) return new Search(Collections.emptyList(),warnings,ComponentDownloader.CODE_CATALOG_FETCH_FAILED);
        ExecutorService executor=Executors.newFixedThreadPool(urls.size(), task -> {
            Thread thread=new Thread(task,"component-catalog");thread.setDaemon(true);return thread;
        });
        CompletionService<Loaded> completed=new ExecutorCompletionService<>(executor);
        List<Future<Loaded>> pending=new ArrayList<>();
        for(int i=0;i<urls.size();i++) {
            final String url=urls.get(i);final int priority=i;
            pending.add(completed.submit(() -> {
                try { return new Loaded(url,priority,fetcher.fetch(url,CONNECT_TIMEOUT_MS,READ_TIMEOUT_MS),""); }
                catch(Exception failure) { return new Loaded(url,priority,null,String.valueOf(failure)); }
            }));
        }
        List<Candidate> candidates=new ArrayList<>();
        Set<String> received=new LinkedHashSet<>();
        int catalogsRead=0;
        boolean anyId=false, anyAbi=false;
        long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(budgetMs);
        try {
            for(int i=0;i<urls.size();i++) {
                long remaining=deadline-System.nanoTime();
                if(remaining<=0) break;
                Future<Loaded> future=completed.poll(remaining,TimeUnit.NANOSECONDS);
                if(future==null) break;
                Loaded loaded=future.get();received.add(loaded.url);
                if(loaded.catalog==null) { warnings.add("组件目录源不可用："+loaded.url+"："+loaded.error);continue; }
                catalogsRead++;
                ComponentDownloader.Catalog.Entry best=null;
                for(ComponentDownloader.Catalog.Entry entry:loaded.catalog.components) {
                    if(!entry.id.equals(id)) continue;
                    anyId=true;
                    if(!entry.abiCompatible(abi)) continue;
                    anyAbi=true;
                    if(appVersion>0&&entry.minAppVersion>appVersion) continue;
                    if(best==null||compareCandidate(entry,best,preferSigned)>0) best=entry;
                }
                if(best!=null) candidates.add(new Candidate(loaded.url,defaultUrl,best,loaded.priority,loaded.catalog));
            }
        } catch(InterruptedException interrupted) {
            Thread.currentThread().interrupt();ComponentCancellation.check();
        } catch(Exception failure) {
            warnings.add("组件多源查询失败："+failure);
        } finally {
            for(Future<Loaded> future:pending) future.cancel(true);
            executor.shutdownNow();
        }
        for(String url:urls) if(!received.contains(url)) warnings.add("组件目录源超时（共享预算"+budgetMs+"ms）："+url);
        candidates.sort((left,right) -> {
            int version=compareCandidate(right.entry,left.entry,preferSigned);
            return version!=0?version:Integer.compare(left.priority,right.priority);
        });
        String error="";
        if(candidates.isEmpty()) {
            // A failed or timed-out source may be the only one publishing this component.
            if(!anyId) error=catalogsRead==urls.size()?ComponentDownloader.CODE_CATALOG_MISSING_COMPONENT
                    :ComponentDownloader.CODE_CATALOG_FETCH_FAILED;
            else error=anyAbi?ComponentDownloader.CODE_MIN_APP_VERSION:ComponentDownloader.CODE_CATALOG_ABI_UNAVAILABLE;
        }
        return new Search(candidates,warnings,error);
    }

    // A legacy mirror (or row) must not mask the signed migration release. Verification
    // still happens in the transaction, and failure there never retries an unsigned row.
    private static int compareCandidate(ComponentDownloader.Catalog.Entry left,
                                        ComponentDownloader.Catalog.Entry right, boolean preferSigned) {
        if (preferSigned && (left.release == null) != (right.release == null)) return left.release == null ? -1 : 1;
        return compare(left, right);
    }

    static int compare(ComponentDownloader.Catalog.Entry left,ComponentDownloader.Catalog.Entry right) {
        int code=Integer.compare(left.versionCode,right.versionCode);
        return code!=0?code:ComponentStore.compareVersions(left.version,right.version);
    }
}
