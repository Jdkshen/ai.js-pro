#pragma once

#include <unordered_map>

extern "C" {
#include "quickjs.h"
}

// One tracker per JSRuntime. The hook runs before Promise reactions do, so
// retain the actual promise until the outer turn has drained its microtasks.
class QuickJsRejections {
public:
    void install(JSContext *context) {
        JS_SetHostPromiseRejectionTracker(JS_GetRuntime(context), track, this);
    }

    template<class Report>
    void checkpoint(JSContext *context, Report report) {
        if (pending.empty()) return;
        // Formatting arbitrary rejection values can itself invoke JavaScript.
        decltype(pending) batch;
        batch.swap(pending);
        for (const auto &entry : batch) {
            JSValue reason = JS_PromiseResult(context, entry.second);
            report(reason);
            JS_FreeValue(context, reason);
            JS_FreeValue(context, entry.second);
        }
    }

    void close(JSContext *context) {
        JS_SetHostPromiseRejectionTracker(JS_GetRuntime(context), nullptr, nullptr);
        for (const auto &entry : pending) JS_FreeValue(context, entry.second);
        pending.clear();
    }

private:
    std::unordered_map<void *, JSValue> pending;

    static void track(JSContext *context, JSValueConst promise, JSValueConst,
                      bool handled, void *opaque) {
        auto &entries = static_cast<QuickJsRejections *>(opaque)->pending;
        void *key = JS_VALUE_GET_PTR(promise);
        if (!handled) {
            auto inserted = entries.emplace(key, promise);
            if (inserted.second) JS_DupValue(context, promise);
        } else {
            auto entry = entries.find(key);
            if (entry != entries.end()) {
                JS_FreeValue(context, entry->second);
                entries.erase(entry);
            }
        }
    }
};
