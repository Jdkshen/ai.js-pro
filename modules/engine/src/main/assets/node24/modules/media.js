// SPDX-License-Identifier: MIT
/*
 * Node24 media 模块（task-158）：真实 MediaPlayer 播放 / AudioManager 音量 / 本地音频扫描。
 * 宿主协议：kind:"media"，action = play|pause|resume|stop|isPlaying|duration|position|seek|
 * getVolume|setVolume|scanAudio（见 Node24HostBridge.handleMedia）。
 *
 * 兼容 Pro 语义的常用入口：
 *   media.playMusic(path[, volume]) / stopMusic / pauseMusic / resumeMusic / isMusicPlaying
 *   media.getMusicDuration() / seekToMusic(ms) / getMusicPosition()
 *   media.playSound(path[, volume, loop]) / stopSound()
 *   media.getVolume([stream]) -> {stream, volume, max}；media.setVolume(volume[, stream])
 *   media.scanAudio([{dir, limit}]) -> [{path,name,size}]
 *   media.music = {play,pause,resume,stop,isPlaying,getVolume,setVolume,scan,...}
 */
(function () {
  'use strict';

  if (typeof globalThis.__ajsRegisterModule !== 'function') {
    throw new Error('[Auto.js] media 模块必须在 Node24 prelude 之后加载（缺少 __ajsRegisterModule）');
  }

  globalThis.__ajsRegisterModule('media', function (api) {
    var nodePath = require('path');

    function apiError(message) {
      var error = new Error('[Auto.js] media: ' + message);
      error.name = 'AutoJsMediaError';
      return error;
    }

    function hostCall(action, fields) {
      var request = { kind: 'media', action: action };
      if (fields) {
        for (var key in fields) {
          if (Object.prototype.hasOwnProperty.call(fields, key)) {
            request[key] = fields[key];
          }
        }
      }
      var raw;
      try {
        raw = globalThis.__autojsHostRaw(JSON.stringify(request));
      } catch (error) {
        throw apiError('宿主桥不可用：' + String(error && error.message || error));
      }
      var response;
      try {
        response = JSON.parse(raw);
      } catch (error) {
        throw apiError('宿主返回非法 JSON：' + raw);
      }
      if (!response || response.ok !== true) {
        throw apiError((response && response.error) || (action + ' 失败'));
      }
      return response.value;
    }

    function normalizeSource(value, label) {
      if (typeof value !== 'string' || value.trim() === '') {
        throw new TypeError('media.' + label + ' 需要非空文件路径或 http(s) URL');
      }
      var source = value.trim();
      if (/^https?:\/\//i.test(source) || /^file:\/\//i.test(source)) {
        return source;
      }
      var base = globalThis.__ajsScriptFile ? nodePath.dirname(globalThis.__ajsScriptFile) : globalThis.__ajsProjectDir;
      return nodePath.resolve(base || process.cwd(), source);
    }

    /** task-171：把宿主返回的播放信息包装成 Pro 风格 player 对象。 */
    function wrapPlayer(value, source) {
      var player = {};
      Object.defineProperty(player, 'duration', {
        enumerable: true,
        get: function () { return Number(hostCall('duration')) || 0; }
      });
      Object.defineProperty(player, 'currentPosition', {
        enumerable: true,
        get: function () { return Number(hostCall('position')) || 0; }
      });
      Object.defineProperty(player, 'path', { enumerable: true, value: source });
      player.pause = function () { return hostCall('pause'); };
      player.start = function () { return hostCall('resume'); };
      player.resume = player.start;
      player.seekTo = function (position) { return hostCall('seek', { position: Math.max(0, Number(position) || 0) }); };
      player.stop = function () { return hostCall('stop'); };
      player.release = function () { return player.stop(); };
      player.isPlaying = function () { return hostCall('isPlaying'); };
      player.setScreenOnWhilePlaying = function (enabled) { return hostCall('setScreenOnWhilePlaying', {enabled: !!enabled}); };
      player.setLooping = function (enabled) { return hostCall('setLooping', {enabled: !!enabled}); };
      player.awaitForCompletion = function (timeout) {
        var limit = Number(timeout);
        if (!isFinite(limit) || limit <= 0) { limit = 10 * 60 * 1000; }
        return new Promise(function (resolve, reject) {
          var deadline = Date.now() + limit;
          function poll() {
            var playing;
            try { playing = hostCall('isPlaying'); } catch (error) { reject(error); return; }
            if (!playing) { resolve(true); return; }
            if (Date.now() >= deadline) { reject(apiError('等待音乐播放完成超时（' + limit + 'ms）')); return; }
            setTimeout(poll, 300);
          }
          poll();
        });
      };
      return player;
    }

    function play(source, options) {
      var opts = typeof options === 'number' ? { volume: options } : (options || {});
      var value = hostCall('play', {
        path: normalizeSource(source, 'playMusic'),
        volume: opts.volume,
        looping: opts.looping === true || opts.loop === true
      });
      return wrapPlayer(value, source);
    }

    // Each constructor owns a separate native player. Replacing the id on reset also
    // prevents an old completion from resolving a later prepare/seek operation.
    class MediaPlayer {
      constructor() {
        this._pending = new Map();
        this._create();
      }
      _create() {
        this._error = null;
        this._active = false;
        this._id = hostCall('player', {op: 'create'});
        this._detach = globalThis.__autojsOn('media_player_' + this._id, event => {
          if (event === 'complete') this._active = false;
          if (event.startsWith('error:')) {
            this._active = false;
            this._error = apiError(event);
            this._cancel(this._error);
          } else this._settle(event);
        });
      }
      _call(op, args) {
        if (!this._id) throw apiError('MediaPlayer 已释放');
        return hostCall('player', Object.assign({op, playerId: this._id}, args));
      }
      _settle(event, error) {
        var wait = this._pending.get(event);
        if (!wait) return;
        this._pending.delete(event);
        clearTimeout(wait.timer);
        autojs.cancelKeepRunning(wait.hold);
        if (error) wait.reject(error); else wait.resolve();
      }
      _cancel(error) {
        for (var name of Array.from(this._pending.keys())) this._settle(name, error);
      }
      _wait(event, op, args) {
        if (this._error) return Promise.reject(this._error);
        if (this._pending.has(event)) {
          if (event === 'complete') return this._pending.get(event).promise;
          return Promise.reject(apiError('上一次操作尚未完成：' + event));
        }
        var wait = {hold: autojs.keepRunning()};
        wait.promise = new Promise((resolve, reject) => Object.assign(wait, {resolve, reject}));
        this._pending.set(event, wait);
        if (op) {
          wait.timer = setTimeout(() => {
            this._error = apiError(op + ' 超时，请 reset 后重试');
            this._cancel(this._error);
          }, 30000);
          try { this._call(op, args); } catch (error) { this._settle(event, error); }
        }
        return wait.promise;
      }
      get duration() { return this._call('duration'); }
      get currentPosition() { return this._call('position'); }
      get isPlaying() { return this._call('isPlaying'); }
      get androidMediaPlayer() { return globalThis.__ajsRawValue(this._call('native')); }
      setDataSource(path) {
        this._call('source', {path: /^content:\/\//.test(path) ? path : normalizeSource(path, 'setDataSource')});
      }
      setVolume(left, right) {
        if (right == null) right = left;
        if (![left, right].every(n => Number.isFinite(n) && n >= 0 && n <= 1)) throw new RangeError('音量范围 0..1');
        this._call('volume', {left, right});
      }
      setLooping(enabled) { this._call('loop', {enabled: !!enabled}); }
      setScreenOnWhilePlaying(enabled) { this._call('screen', {enabled: !!enabled}); }
      prepare() { return this._wait('prepared', 'prepare'); }
      prepareSync() { this._call('prepareSync'); }
      seekTo(ms) {
        if (!Number.isInteger(ms) || ms < 0 || ms > 2147483647) return Promise.reject(new RangeError('播放位置需要非负整数'));
        return this._wait('seek', 'seek', {ms});
      }
      async play(uri, volume, looping) {
        this.reset();
        this.setDataSource(uri);
        this.setVolume(volume == null ? 1 : volume);
        this.setLooping(looping);
        await this.prepare();
        this.start();
      }
      start() { this._call('start'); this._active = true; }
      pause() { this._call('pause'); }
      stop() {
        this._call('stop');
        this._active = false;
        this._settle('complete');
        this._cancel(apiError('播放已停止'));
      }
      awaitForCompletion() {
        if (this._error) return Promise.reject(this._error);
        return this._active ? this._wait('complete') : Promise.resolve();
      }
      reset() {
        if (!this._id) throw apiError('MediaPlayer 已释放');
        this.release();
        this._create();
      }
      release() {
        if (!this._id) return;
        try { this._call('release'); }
        finally {
          this._id = 0;
          this._active = false;
          this._detach();
          this._cancel(apiError('MediaPlayer 已释放'));
        }
      }
    }
    var autojs = globalThis.$autojs;
    var media = {
      MediaPlayer: MediaPlayer,
      playMusic: function (path, options) { return play(path, options); },
      stopMusic: function () { return hostCall('stop'); },
      pauseMusic: function () { return hostCall('pause'); },
      resumeMusic: function () { return hostCall('resume'); },
      isMusicPlaying: function () { return hostCall('isPlaying'); },
      getMusicDuration: function () { return hostCall('duration'); },
      getMusicPosition: function () { return hostCall('position'); },
      seekToMusic: function (position) { return hostCall('seek', { position: Math.max(0, Number(position) || 0) }); },
      playSound: function (path, volume, loop) { return play(path, { volume: volume, looping: loop }); },
      stopSound: function () { return hostCall('stop'); },
      getVolume: function (stream) { return hostCall('getVolume', { stream: stream || 'music' }); },
      setVolume: function (volume, stream) {
        const value = Number(volume);
        if ((typeof volume !== 'number' && typeof volume !== 'string') ||
            !String(volume).trim() || !Number.isFinite(value)) {
          throw new TypeError('media.setVolume 需要有效音量');
        }
        return hostCall('setVolume', { volume: value, stream: stream || 'music' });
      },
      getMaxVolume: function (stream) {
        return hostCall('getVolume', { stream: stream || 'music' }).max;
      },
      scanAudio: function (options) {
        var opts = options || {};
        return hostCall('scanAudio', { dir: opts.dir || '', limit: opts.limit });
      },
      /** 通知媒体库扫描（Pro 兼容；真实扫描由系统媒体服务异步完成）。 */
      scanFile: function (file) {
        if (typeof file !== 'string' || file.trim() === '') {
          throw new TypeError('media.scanFile 需要文件路径');
        }
        var source = normalizeSource(file, 'scanFile');
        if (/^file:\/\//i.test(source)) source = require('node:url').fileURLToPath(source);
        return hostCall('scanFile', {path: source});
      }
    };

    media.music = {
      play: media.playMusic,
      pause: media.pauseMusic,
      resume: media.resumeMusic,
      stop: media.stopMusic,
      isPlaying: media.isMusicPlaying,
      getDuration: media.getMusicDuration,
      position: media.getMusicPosition,
      seek: media.seekToMusic,
      getVolume: media.getVolume,
      setVolume: media.setVolume,
      scan: media.scanAudio
    };
    media.scanMusic = media.scanAudio;
    return media;
  });
})();
