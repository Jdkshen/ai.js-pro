
module.exports = function(__runtime__, scope){

    var __selector__ = __runtime__.selector();
    var __obj__ = new java.lang.Object();

    // Scrolling the entire tree can scroll a child and its parent, then
    // return false because non-scrollable siblings rejected the action.
    var scrollOne = function (method) {
        return function (first, column) {
            var byPosition = method === 'scrollTo';
            var index = byPosition || first === undefined ? 0 : first;
            if (typeof index !== 'number' || index < 0 || index >= 2147483647 ||
                index !== Math.floor(index)) {
                throw new RangeError('scroll index must be a non-negative integer');
            }
            var node = selector().scrollable(true).enabled(true).findOnce(index);
            if (!node) return false;
            return byPosition ? node.scrollTo(first, column) : node[method]();
        };
    };

    var exposeProgress = !("progress" in scope);
    var exposeSelection = !("selection" in scope);
    for(var method in __selector__){
        if(!(method in __obj__) && !(method in scope)){
            if (/^scroll(Forward|Backward|Up|Down|Left|Right|To)$/.test(method)) {
                scope[method] = scrollOne(method);
                continue;
            }
            scope[method] = (function(method) {
                return function(){
                    var s = selector();
                    return s[method].apply(s, Array.prototype.slice.call(arguments));
                };
            })(method);
        }
    }

    // Rhino may enumerate write-only bean properties as selector methods.
    // Forward the short names to actual methods, never a missing bean getter.
    if (exposeProgress) scope.progress = scope.setProgress;
    if (exposeSelection) scope.selection = scope.setSelection;

    return function(){
        return __runtime__.selector();
    };
}

