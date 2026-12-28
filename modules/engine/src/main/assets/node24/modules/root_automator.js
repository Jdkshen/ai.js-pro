// SPDX-License-Identifier: MIT
/*
 * Node24 root_automator 最小实现（task-171）。
 *
 * 默认 root:true 通过 su -c 执行 Android input 命令。
 * 显式 adb:true 复用 Android 单指通道和当前选定的内置 ADB / 外部 Shizuku。
 * 多点触控最小实现：touchDown/touchMove/touchUp 会按每根手指的起点/终点近似为 tap/swipe，
 * 不产生真实多点手势（真实多点需要 sendevent/root 输入设备通道，后续可扩展）。
 */
(function () {
  'use strict';
  if (typeof globalThis.__ajsRegisterModule !== 'function') {
    throw new Error('[Auto.js] root_automator 模块必须在 Node24 prelude 之后加载');
  }
  globalThis.__ajsRegisterModule('root_automator', function () {
    if (globalThis.__ajsDisplayShell === true) throw apiError('VD_SHELL_UNSUPPORTED：虚拟屏不支持直接写入触摸设备');
    var childProcess = require('child_process');

    function apiError(message) {
      var error = new Error('[Auto.js] root_automator: ' + message);
      error.name = 'AutoJsRootAutomatorError';
      return error;
    }

    function exec(command, timeout) {
      try {
        var out = childProcess.execSync(command, { encoding: 'utf8', timeout: timeout || 15000, stdio: 'pipe' });
        return String(out == null ? '' : out);
      } catch (error) {
        var detail = String((error && error.stderr) || (error && error.message) || error);
        throw apiError('执行失败（' + command + '）：' + detail.trim());
      }
    }

    function rootShell(command) {
      return exec('su -c ' + JSON.stringify(String(command)));
    }

    function assertRoot() {
      var out;
      try {
        out = rootShell('id');
      } catch (error) {
        throw apiError('需要 root 权限，但 su 不可用或未授权；请在 Root 管理器中授权 AI.js Pro 后重试');
      }
      if (!/uid=0\b/.test(out)) {
        throw apiError('su 返回的不是 root（' + out.trim() + '）；请在 Root 管理器中授权 AI.js Pro');
      }
    }

    function number(value, label) {
      var n = Number(value);
      if (!isFinite(n)) { throw apiError(label + ' 必须是数字，收到：' + value); }
      return Math.round(n);
    }

    function useAdb(options) {
      if (options && options.adb === true && options.root === true)
        throw apiError('adb 与 root 不能同时启用');
      if (options && options.root === false && options.adb !== true)
        throw apiError('必须指定 adb 或 root 通道之一');
      return !!options && options.adb === true;
    }

    // The Java bridge owns this Closeable for the life of the current script,
    // including exit and cancellation. Never fall back to su after a failed input.
    function AdbAutomator() {
      var api = globalThis.$autojs;
      var Adapter = api.java.findClass('com.stardust.autojs.core.inputevent.RootAutomator2');
      var target = new Adapter(api.androidContext, true);
      var closed = false;
      var pending = Promise.resolve();
      var activeId = 0;
      function send(method, args) {
        if (closed) return Promise.reject(apiError('RootAutomator2 已经 exit()'));
        var task = pending.then(function () {
          if (method === 'touchUp' && !args.length) args.push(activeId);
          return target[method].invoke(target, args, 'io');
        }).then(function () {
          if (method === 'touchDown') activeId = args[2];
          if (method === 'touchUp') activeId = 0;
          return true;
        });
        pending = task.catch(function () {});
        return task;
      }
      this.isAdb = function () { return true; };
      this.tap = function (x, y) { return send('tap', [number(x,'x'), number(y,'y')]); };
      this.press = function (x, y, duration) {
        return send('press', [number(x,'x'), number(y,'y'), number(duration || 500,'duration')]);
      };
      this.longClick = this.press;
      this.longPress = function (x, y) {
        return send('longPress', [number(x,'x'), number(y,'y')]);
      };
      this.swipe = function (x, y, x2, y2, duration) {
        return send('swipe', [number(x,'x'), number(y,'y'), number(x2,'x2'), number(y2,'y2'),
            number(duration || 300,'duration')]);
      };
      ['touchDown','touchMove','touchUp'].forEach(function (name) {
        this[name] = function (points) {
          if (Array.isArray(points) && points.length !== 1)
            return Promise.reject(apiError('adb 通道只支持单指触摸'));
          var p = Array.isArray(points) ? points[0] : points;
          if (name === 'touchUp') {
            var upId = typeof p === 'number' ? p : p && p.id;
            return send(name, upId == null ? [] : [number(upId,'id')]);
          }
          if (typeof p === 'number' && arguments.length >= 2)
            p = { x: p, y: arguments[1], id: arguments[2] };
          if (!p || typeof p !== 'object') return Promise.reject(apiError('需要 {x,y,id} 触点'));
          return send(name, [number(p.x,'x'), number(p.y,'y'), p.id == null ? 0 : number(p.id,'id')]);
        };
      }, this);
      this.flush = function () { return send('flush', []); };
      this.exit = function () {
        if (!closed) {
          closed = true;
          pending = pending.then(function () {
            return target.close.invoke(target, [], 'io');
          }).then(function () { return true; });
        }
        return pending;
      };
    }
    function RootAutomator2(options) {
      if (useAdb(options)) return new AdbAutomator();
      this._exited = false;
      this._down = [];
    }
    AdbAutomator.prototype = Object.create(RootAutomator2.prototype);
    RootAutomator2.prototype.isAdb = function () { return false; };

    RootAutomator2.prototype._ensure = function () {
      if (this._exited) { throw apiError('RootAutomator2 已经 exit()'); }
    };

    RootAutomator2.prototype.tap = function (x, y) {
      this._ensure();
      rootShell('input tap ' + number(x, 'x') + ' ' + number(y, 'y'));
      return Promise.resolve(true);
    };

    RootAutomator2.prototype.press = function (x, y, duration) {
      this._ensure();
      rootShell('input swipe ' + number(x, 'x') + ' ' + number(y, 'y') + ' ' + number(x, 'x') + ' ' + number(y, 'y') + ' ' + number(duration || 500, 'duration'));
      return Promise.resolve(true);
    };

    RootAutomator2.prototype.longClick = RootAutomator2.prototype.press;

    RootAutomator2.prototype.swipe = function (x1, y1, x2, y2, duration) {
      this._ensure();
      rootShell('input swipe ' + number(x1, 'x1') + ' ' + number(y1, 'y1') + ' ' + number(x2, 'x2') + ' ' + number(y2, 'y2') + ' ' + number(duration || 300, 'duration'));
      return Promise.resolve(true);
    };

    RootAutomator2.prototype.touchDown = function (points) {
      this._ensure();
      var list = Array.isArray(points) ? points : [points];
      this._down = list.map(function (p) {
        return { x: number(p.x, 'x'), y: number(p.y, 'y'), id: Number(p.id || 0) };
      });
      return Promise.resolve(true);
    };

    RootAutomator2.prototype.touchMove = function (points) {
      this._ensure();
      var list = Array.isArray(points) ? points : [points];
      for (var i = 0; i < list.length; i++) {
        var p = list[i];
        var down = null;
        for (var j = 0; j < this._down.length; j++) {
          if (this._down[j].id === Number(p.id || 0)) { down = this._down[j]; break; }
        }
        if (down) { down.x = number(p.x, 'x'); down.y = number(p.y, 'y'); }
      }
      return Promise.resolve(true);
    };

    RootAutomator2.prototype.touchUp = function () {
      this._ensure();
      // 最小实现：每根手指从起点到当前位置近似一次 swipe，避免留下“按住”状态。
      for (var i = 0; i < this._down.length; i++) {
        var p = this._down[i];
        rootShell('input swipe ' + p.x + ' ' + p.y + ' ' + p.x + ' ' + p.y + ' 100');
      }
      this._down = [];
      return Promise.resolve(true);
    };

    RootAutomator2.prototype.flush = function () { this._ensure(); return Promise.resolve(true); };
    RootAutomator2.prototype.exit = function () { this._exited = true; return Promise.resolve(true); };

    function createRootAutomator2(options) {
      return Promise.resolve().then(function () {
        if (useAdb(options)) {
          return require('shizuku').shell('id -u', {timeout: 5000, maxOutput: 1024}).then(function (result) {
            if (result.code !== 0 || !/^(0|2000)$/.test(String(result.result).trim()))
              throw apiError('ADB / Shizuku 未就绪：' + (result.error || '请检查连接和授权'));
            return new AdbAutomator();
          });
        }
        assertRoot();
        return new RootAutomator2();
      });
    }

    function RootAutomator(options) {
      var instance = new RootAutomator2(options);
      return instance;
    }

    return {
      createRootAutomator2: createRootAutomator2,
      RootAutomator2: RootAutomator2,
      RootAutomator: RootAutomator,
      createRootAutomator: createRootAutomator2
    };
  });
})();
