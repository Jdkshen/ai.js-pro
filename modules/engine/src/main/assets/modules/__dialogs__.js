
module.exports = function(__runtime__, scope){
    var dialogs =  {};

    dialogs.rawInput = function(title, prefill, callback){
       prefill = prefill || "";
       if(isUiThread() && !callback){
           return new Promise(function(resolve, reject){
               rtDialogs().rawInput(title, prefill, function(){
                   resolve.apply(null, Array.prototype.slice.call(arguments));
               });
           });
       }
       return rtDialogs().rawInput(title, prefill, callback ? callback : null);
    };

    dialogs.input = function(title, prefill, callback){
        prefill = prefill || "";
        if(isUiThread() && !callback){
            return new Promise(function(resolve, reject){
               rtDialogs().rawInput(title, prefill, function(str){
                   resolve(eval(str));
               });
            });
        }
        if(callback){
            dialogs.rawInput(title, prefill, function(str){
                callback(eval(str));
            });
            return;
        }
        return eval(dialogs.rawInput(title, prefill), callback ? callback : null);
    }

    dialogs.prompt = dialogs.rawInput;

    dialogs.alert = function(title, prefill, callback){
        prefill = prefill || "";
        if(isUiThread() && !callback){
            return new Promise(function(resolve, reject){
                rtDialogs().alert(title, prefill, function(){
                    resolve.apply(null, Array.prototype.slice.call(arguments));
                });
            });
        }
        return rtDialogs().alert(title, prefill, callback ? callback : null);
    }

    dialogs.confirm = function(title, prefill, callback){
        prefill = prefill || "";
         if(isUiThread() && !callback){
            return new Promise(function(resolve, reject){
                rtDialogs().confirm(title, prefill, function(){
                    resolve.apply(null, Array.prototype.slice.call(arguments));
                });
            });
        }
        return rtDialogs().confirm(title, prefill, callback ? callback : null);
    }

    dialogs.select = function(title, items, callback){
        if(items instanceof Array){
             if(isUiThread() && !callback){
                return new Promise(function(resolve, reject){
                    rtDialogs().select(title, items, function(){
                        resolve.apply(null, Array.prototype.slice.call(arguments));
                    });
                });
            }
            return rtDialogs().select(title, items, callback ? callback : null);
        }
        return rtDialogs().select(title, [].slice.call(arguments, 1), null);
    }

    dialogs.singleChoice = function(title, items, index, callback){
        index = index || 0;
        if(isUiThread() && !callback){
            return new Promise(function(resolve, reject){
                rtDialogs().singleChoice(title, index, items, function(){
                    resolve.apply(null, Array.prototype.slice.call(arguments));
                });
            });
        }
        return rtDialogs().singleChoice(title, index, items, callback ? callback : null);
    }

    dialogs.multiChoice = function(title, items, index, callback){
        index = index || [];
        if(isUiThread() && !callback){
            return new Promise(function(resolve, reject){
                rtDialogs().multiChoice(title, index, items, function(r){
                    resolve(javaArrayToJsArray(r));
                });
            });
        }
        if(callback){
            return rtDialogs().multiChoice(title, index, items, function(r){
                callback(javaArrayToJsArray(r));
            });
        }
        return javaArrayToJsArray(rtDialogs().multiChoice(title, index, items, null));

    }

    var propertySetters = {
        "title": null,
        "titleColor": {adapter: parseColor},
        "buttonRippleColor": {adapter: parseColor},
        "icon": null,
        "content": null,
        "contentColor": {adapter: parseColor},
        "contentLineSpacing": null,
        "items": null,
        "itemsColor": {adapter: parseColor},
        "positive": {method: "positiveText"},
        "positiveColor": {adapter: parseColor},
        "neutral": {method: "neutralText"},
        "neutralColor": {adapter: parseColor},
        "negative": {method: "negativeText"},
        "negativeColor": {adapter: parseColor},
        "cancelable": null,
        "canceledOnTouchOutside": null,
        autoDismiss: null
    };

    dialogs.build = function(properties){
        // PDF §2.11：自定义对话框可以用 type 属性覆盖默认的对话框类型
        var type = (properties.type === undefined) ? null : properties.type;
        var builder = Object.create(__runtime__.dialogs.newBuilder(type));
        builder.thread = threads.currentThread();
        for(var name in properties){
            if(!properties.hasOwnProperty(name) || name === "canceledOnTouchOutside"){
                continue;
            }
            applyDialogProperty(builder, name, properties[name]);
        }
        // MaterialDialog.cancelable also sets the outside flag. Apply the
        // more specific option last, without unlocking a non-cancelable dialog.
        if(properties.hasOwnProperty("canceledOnTouchOutside")){
            applyDialogProperty(builder, "canceledOnTouchOutside",
                properties.cancelable !== false && properties.canceledOnTouchOutside);
        }
        applyOtherDialogProperties(builder, properties);
        return ui.run(()=> builder.buildDialog());
    }

    // PDF §2.11（Pro 8.8.5 新增）：设置所有对话框的默认类型
    // overlay / app / app-or-overlay / foreground-or-overlay
    dialogs.setDefaultDialogType = function(type){
        __runtime__.dialogs.setDefaultDialogType(type);
    };

    dialogs.getDefaultDialogType = function(){
        return __runtime__.dialogs.getDefaultDialogType();
    };

    function applyDialogProperty(builder, name, value){
        if(!propertySetters.hasOwnProperty(name)){
            return;
        }
        var propertySetter = propertySetters[name] || {};
        if(propertySetter.method == undefined){
            propertySetter.method = name;
        }
        if(propertySetter.adapter){
            value = propertySetter.adapter(value);
        }
        builder[propertySetter.method].call(builder, value);
    }

    function applyOtherDialogProperties(builder, properties){
        if(properties.inputHint != undefined || properties.inputPrefill != undefined){
            builder.input(wrapNonNullString(properties.inputHint), wrapNonNullString(properties.inputPrefill),
                function(dialog, input){
                    // Prefill can run before buildDialog() has returned the script wrapper.
                    var built = builder.getDialog();
                    if(built != null) built.emit("input_change", built, input.toString());
                })
                   .alwaysCallInputCallback();
        }
        if(properties.items != undefined){
            var itemsSelectMode = properties.itemsSelectMode;
            // Keep explicit itemsSelectMode authoritative, including "select".
            var shorthand = itemsSelectMode == null;
            if(shorthand){
                if(properties.singleChoice === true && properties.multiChoice === true){
                    throw new Error("singleChoice and multiChoice cannot both be true");
                }
                if(properties.singleChoice === true) itemsSelectMode = 'single';
                if(properties.multiChoice === true) itemsSelectMode = 'multi';
            }
            if(itemsSelectMode == undefined || itemsSelectMode == 'select'){
                builder.itemsCallback(function(dialog, view, position, text){
                    builder.dialog.emit("item_select", position, text.toString(), builder.dialog);
                });
            }else if((itemsSelectMode == 'single' || itemsSelectMode == 'singleChoice')){
                builder.itemsCallbackSingleChoice(properties.itemsSelectedIndex == undefined ? -1 : properties.itemsSelectedIndex,
                    function(dialog, view, which, text){
                        builder.dialog.emit("single_choice", which, text == null ? "" : text.toString(), builder.dialog);
                        return true;
                    });
                // Without OK, MaterialDialog only delivers a radio tap when it auto-dismisses.
                if(shorthand && properties.positive == null && properties.autoDismiss === false){
                    builder.alwaysCallSingleChoiceCallback();
                }
            }else if((itemsSelectMode == 'multi' || itemsSelectMode == 'multiChoice')){
                builder.itemsCallbackMultiChoice(properties.itemsSelectedIndex == undefined ? null : properties.itemsSelectedIndex,
                    function(dialog, indices, texts){
                        builder.dialog.emit("multi_choice", toJsArray(indices, (l, i)=> parseInt(l[i])),
                            toJsArray(texts, (l, i)=> l[i].toString()), builder.dialog);
                        return true;
                    });
                // With OK let MaterialDialog submit the final list exactly once.
                if(shorthand && properties.positive == null) builder.alwaysCallMultiChoiceCallback();
            }else{
                throw new Error("unknown itemsSelectMode " + itemsSelectMode);
            }
        }
        if(properties.progress != undefined){
            var progress = properties.progress;
            var indeterminate = (progress.max == -1);
            builder.progress(indeterminate, progress.max, !!progress.showMinMax);
            builder.progressIndeterminateStyle(!!progress.horizontal);
        }
        if(properties.checkBoxPrompt != undefined || properties.checkBoxChecked != undefined){
            builder.checkBoxPrompt(wrapNonNullString(properties.checkBoxPrompt),  !!properties.checkBoxChecked,
                function(view, checked){
                    builder.getDialog().emit("check", checked, builder.getDialog());
                });
        }
        if(properties.customView != undefined) {
            let customView = properties.customView;
            if(typeof(customView) == 'xml' || typeof(customView) == 'string') {
                customView = ui.run(() => ui.inflate(customView));
            }
            let wrapInScrollView = (properties.wrapInScrollView === undefined) ? true : properties.wrapInScrollView;
            builder.customView(customView, wrapInScrollView);
        }
    }

    function wrapNonNullString(str){
        if(str == null || str == undefined){
            return "";
        }
        return str;
    }

    function javaArrayToJsArray(javaArray){
        var jsArray = [];
        var len = javaArray.length;
        for (var i = 0;i < len;i++){
            jsArray.push(javaArray[i]);
        }
        return jsArray;
    }

    function toJsArray(javaArray, adapter){
        var jsArray = [];
        var len = javaArray.length;
        for (var i = 0;i < len;i++){
            jsArray.push(adapter(javaArray, i));
        }
        return jsArray;
    }

    function rtDialogs(){
        var d = __runtime__.dialogs;
        if(!isUiThread()){
            return d.nonUiDialogs;
        }else{
            return d;
        }
    }

    function isUiThread(){
        return android.os.Looper.myLooper() == android.os.Looper.getMainLooper();
    }

    function parseColor(c){
        if(typeof(c) == 'string'){
            return colors.parseColor(c);
        }
        return c;
    }

    scope.rawInput = dialogs.rawInput.bind(dialogs);

    scope.alert = dialogs.alert.bind(dialogs);

    scope.confirm = dialogs.confirm.bind(dialogs);

    scope.prompt = dialogs.prompt.bind(dialogs);

    return dialogs;
}
