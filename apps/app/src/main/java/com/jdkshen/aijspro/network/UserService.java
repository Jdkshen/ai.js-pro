package com.jdkshen.aijspro.network;

import com.jakewharton.retrofit2.adapter.rxjava2.HttpException;
import com.jdkshen.aijspro.network.api.UserApi;
import com.jdkshen.aijspro.network.entity.notification.Notification;
import com.jdkshen.aijspro.network.entity.notification.NotificationResponse;
import com.jdkshen.aijspro.network.entity.user.User;
import com.stardust.util.Objects;
import com.tencent.bugly.crashreport.CrashReport;

import org.greenrobot.eventbus.EventBus;

import java.util.List;

import io.reactivex.Observable;
import io.reactivex.schedulers.Schedulers;
import okhttp3.ResponseBody;
import retrofit2.Retrofit;

/**
 * Created by Stardust on 2017/9/20.
 */

public class UserService {

    public static class LoginStateChange {
        private final boolean mOnline;

        public LoginStateChange(boolean online) {
            mOnline = online;
        }

        public boolean isOnline() {
            return mOnline;
        }
    }

    private static final UserService sInstance = new UserService();
    private final Retrofit mRetrofit;
    private UserApi mUserApi;
    private volatile User mUser;

    UserService() {
        mRetrofit = NodeBB.getInstance().getRetrofit();
        mUserApi = mRetrofit.create(UserApi.class);
    }

    public static UserService getInstance() {
        return sInstance;
    }

    public Observable<ResponseBody> login(String userName, final String password) {
        return NodeBB.getInstance()
                .getXCsrfToken()
                .flatMap(token ->
                        mUserApi.login(token, userName, password)
                                .doOnError(error -> {
                                    if (error instanceof HttpException && ((HttpException) error).code() == 403) {
                                        NodeBB.getInstance().invalidateXCsrfToken();
                                    }
                                }))
                .doOnComplete(this::refreshOnlineStatus);

    }


    public Observable<ResponseBody> register(String email, String userName, String password) {
        return NodeBB.getInstance()
                .getXCsrfToken()
                .flatMap(token -> mUserApi.register(token, email, userName, password, password));
    }

    public boolean isOnline() {
        return mUser != null;
    }

    private void setUser(User user) {
        User old = mUser;
        mUser = user;
        if(mUser != null){
            CrashReport.setUserId(mUser.getUid());
        }
        if (!Objects.equals(old, mUser)) {
            if (user == null) {
                NodeBB.getInstance().invalidateXCsrfToken();
            }
            EventBus.getDefault().post(new LoginStateChange(user != null));
        }
    }

    public Observable<Boolean> refreshOnlineStatus() {
        // Login/logout start the refresh even without a downstream subscriber.
        // Replay its one result so a fast response cannot outrun a late observer.
        return mUserApi.me()
                .subscribeOn(Schedulers.io())
                .map(user -> {
                    setUser(user);
                    return true;
                })
                .onErrorReturn(error -> {
                    setUser(null);
                    return false;
                })
                .replay(1)
                .autoConnect(0);
    }

    public Observable<ResponseBody> logout() {
        return NodeBB.getInstance()
                .getXCsrfToken()
                .flatMap(mUserApi::logout)
                .doOnError(Throwable::printStackTrace)
                .doOnComplete(this::refreshOnlineStatus);
    }

    public Observable<User> me() {
        return NodeBB.getInstance().getRetrofit()
                .create(UserApi.class)
                .me()
                .doOnNext(this::setUser)
                .doOnError(error -> setUser(null));
    }


    public Observable<List<Notification>> getNotifications() {
        return NodeBB.getInstance().getRetrofit()
                .create(UserApi.class)
                .getNotifitions()
                .map(NotificationResponse::getNotifications);
    }

}
