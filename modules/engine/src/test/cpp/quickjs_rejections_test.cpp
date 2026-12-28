// Host test: compile quickjs.c, dtoa.c, libregexp.c and libunicode.c as C,
// then link this file as C++17 with third_party/quickjs on the include path.
#include "../../main/cpp/quickjs_rejections.h"
#include <cassert>
#include <cstring>
#include <string>
#include <vector>

struct Engine {
    JSRuntime *runtime = JS_NewRuntime();
    JSContext *context = JS_NewContext(runtime);
    QuickJsRejections tracker;
    std::vector<std::string> errors;

    Engine() { tracker.install(context); }
    ~Engine() {
        tracker.close(context);
        JS_FreeContext(context);
        JS_FreeRuntime(runtime);
    }

    void eval(const char *code) {
        JSValue result = JS_Eval(context, code, std::strlen(code), "entry.js", JS_EVAL_TYPE_GLOBAL);
        assert(!JS_IsException(result));
        JS_FreeValue(context, result);
    }

    void drain() {
        JSContext *job = nullptr;
        int status;
        while ((status = JS_ExecutePendingJob(runtime, &job)) > 0) {}
        assert(status == 0);
        tracker.checkpoint(context, [&](JSValueConst reason) {
            const char *text = JS_ToCString(context, reason);
            assert(text != nullptr);
            errors.emplace_back(text);
            JS_FreeCString(context, text);
        });
    }
};

int main() {
    Engine first;
    Engine second;
    first.eval("Promise.reject('caught').catch(() => {});"
               "var p = Promise.reject('same-turn');"
               "Promise.resolve().then(() => p.catch(() => {}));"
               "Promise.resolve().then(() => { throw Error('failed'); });");
    second.eval("Promise.reject('second');");
    first.drain();
    first.drain();
    assert(first.errors.size() == 1 && first.errors.front() == "Error: failed");
    assert(second.errors.empty());
    second.drain();
    assert(second.errors.size() == 1 && second.errors.front() == "second");

    first.eval("async function tick() { await 1; throw Error('timer'); } tick();");
    first.drain();
    assert(first.errors.size() == 2 && first.errors.back() == "Error: timer");
    first.eval("Promise.reject(null); Promise.reject(null);");
    first.drain();
    assert(first.errors.size() == 4 && first.errors.back() == "null");

    // Shutdown without a final checkpoint must release tracker-owned references.
    second.eval("Promise.reject('aborted');");
}
