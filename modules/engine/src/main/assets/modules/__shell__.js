

module.exports = function(__runtime__, scope){

    scope.SetScreenMetrics = function(w, h){
        __runtime__.getRootShell().SetScreenMetrics(w, h);
    }

    scope.Tap = function(x, y){
        __runtime__.getRootShell().Tap(x, y);
    }

    scope.Swipe = function(x1, y1, x2, y2, duration){
        if(arguments.length == 5){
            __runtime__.getRootShell().Swipe(x1, y1, x2, y2, duration);
        }else{
            __runtime__.getRootShell().Swipe(x1, y1, x2, y2);
        }
    }

    scope.Screencap = function(path){
         __runtime__.getRootShell().Screencap(path);
    }

    scope.KeyCode = function(keyCode){
        __runtime__.getRootShell().KeyCode(keyCode);
    }

    scope.Home = function(){
        return KeyCode(3);
    }

    scope.Back = function(){
        return KeyCode(4);
    }

    scope.Power = function(){
        return KeyCode(26);
    }

    scope.Up = function(){
        return KeyCode(19);
    }

    scope.Down = function(){
        return KeyCode(20);
    }

    scope.Left = function(){
        return KeyCode(21);
    }

    scope.Right = function(){
        return KeyCode(22);
    }

    scope.OK = function(){
        return KeyCode(23);
    }

    scope.VolumeUp = function(){
        return KeyCode(24);
    }

    scope.VolumeDown = function(){
        return KeyCode(25);
    }

    scope.Menu = function(){
        return KeyCode(1);
    }

    scope.Camera = function(){
        return KeyCode(27);
    }

    scope.Text = function(text){
         __runtime__.getRootShell().Text(text);
    }

    scope.Input = scope.Text;

    var defaults = {};
    function parse(opts) {
        if (typeof opts === 'boolean' || typeof opts === 'number') return {root: !!opts};
        if (opts == null) return {};
        if (typeof opts !== 'object' || Array.isArray(opts)) throw new TypeError('shell 需要布尔值或选项对象');
        var config = {};
        Object.keys(opts).forEach(function (key) {
            if ((key === 'root' || key === 'adb' || key === 'shizuku') && typeof opts[key] !== 'boolean')
                throw new TypeError('shell.' + key + ' 需要布尔值');
            config[key] = opts[key];
        });
        if (config.root && (config.adb || config.shizuku)) throw new Error('root 和 adb 不能同时启用');
        return config;
    }
    function shell(cmd, opts) {
        var options = opts == null ? defaults : parse(opts);
        if (options.shizuku || options.adb) {
            if (!scope.shizuku) throw new Error('ADB 后端不可用');
            return scope.shizuku.shell(cmd, options);
        }
        return __runtime__.shell(cmd, options.root ? 1 : 0);
    }
    shell.setDefaultOptions = function (options) { defaults = parse(options); };
    shell.isRootAvailable = function () {
        if (android.os.Process.myUid() === 0) return true;
        var path = String(java.lang.System.getenv('PATH') || '');
        return path.split(':').some(function (dir) {
            if (!dir) return false;
            var file = new java.io.File(dir, 'su');
            return file.isFile() && file.canExecute();
        });
    };
    shell.checkAccess = function (permission) {
        if (permission !== 'adb' && permission !== 'root') throw new TypeError('仅支持 root 或 adb');
        try {
            if (permission === 'root' && !shell.isRootAvailable()) return false;
            if (permission === 'adb' && !(scope.shizuku && scope.shizuku.isAvailable() && scope.shizuku.hasPermission())) return false;
            var result = shell('id -u', permission === 'root' ? {root:true} : {adb:true});
            var uid = String(result.result == null ? result.stdout : result.result).trim();
            return result.code === 0 && (uid === '0' || permission === 'adb' && uid === '2000');
        } catch (e) { return false; }
    };
    return shell;
}
