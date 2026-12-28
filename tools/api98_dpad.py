"""DPAD probes. Start page(displayId), wait for KEY98_READY and run both
sources(displayId) serially. Stop the receiver afterwards. Each probe
requires a matching DOWN/UP pair and checks the received Android key code.
"""

if __package__:
    from .api98_keys import _sender, page
else:
    from api98_keys import _sender, page


def sources(displayId):
    result = {}
    for engine in ('rhino', 'quickjs'):
        prefixes = ('', 'keys.') if engine == 'quickjs' else ('',)
        calls = []
        for prefix in prefixes:
            for code, name in enumerate(('Up', 'Down', 'Left', 'Right', 'OK'), 19):
                method = prefix + name
                calls.append('verify("%s",function(){return %s()},%d);' % (method, method, code))
        result[engine, 'global', 'dpad'] = _sender(displayId, engine, '\n    '.join(calls))
    return result
