
module.exports = function(__runtime__, scope){
    importClass(android.view.KeyEvent);
    var events = Object.create(__runtime__.events);

    events.__asEmitter__ = function(obj, thread){
        var emitter = thread ? events.emitter(thread) : events.emitter();
        // Rhino exposes Java members (including non-event fields) as callable objects.
        // Copy only the EventEmitter API and invoke each Java method with its real receiver.
        ['on','once','addListener','emit','emitSync','eventNames','listenerCount','listeners',
            'prependListener','prependOnceListener','removeAllListeners','removeListener',
            'setMaxListeners','getMaxListeners'].forEach(function (key) {
            if (obj[key] != null || typeof emitter[key] !== 'function') return;
            obj[key] = function () {
                var value = Function.prototype.apply.call(emitter[key], emitter, arguments);
                return value === emitter ? obj : value;
            };
        });
        if (obj.off == null) obj.off = obj.removeListener;
        return obj;
    }
    var keys = {
        "home": KeyEvent.KEYCODE_HOME,
        "menu": KeyEvent.KEYCODE_MENU,
        "back": KeyEvent.KEYCODE_BACK,
        "volume_up": KeyEvent.KEYCODE_VOLUME_UP,
        "volume_down": KeyEvent.KEYCODE_VOLUME_DOWN
    }

    scope.keys = keys;



    return events;
}

