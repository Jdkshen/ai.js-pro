"""Summarize a completed device soak; temperature observations are not an A/B result."""
import argparse
import csv
from collections import Counter
import json
import re
from pathlib import Path
import statistics

parser = argparse.ArgumentParser()
parser.add_argument('directory', type=Path)
args = parser.parse_args()
directory = args.directory
report = json.loads((directory / 'result-final.json').read_text(encoding='utf8'))
pc = [json.loads(line) for line in (directory / 'pc-samples.jsonl').read_text(encoding='utf8').splitlines() if line]
for index, row in enumerate(pc):
    row['snapshotIndex'] = index
pc = [s for s in pc if report['startedAt'] <= s['at'] <= report['finishedAt']]
samples = report['samples']
searches = report['searches']
battery = [s['batteryC'] for s in samples if 0 < s.get('batteryC', -1) < 100]
cpu = [s['maxCpuC'] for s in pc if s.get('maxCpuC') is not None]
hal_battery = []
for row in pc:
    path = directory / f"hal-{row['snapshotIndex']:02}.txt"
    if not path.exists():
        continue
    live = path.read_text(encoding='utf8').split('Current temperatures from HAL:', 1)[-1].split('Current cooling devices from HAL:', 1)[0]
    match = re.search(r'Temperature\{mValue=([\d.]+), mType=2, mName=battery', live)
    if match:
        hal_battery.append({'elapsedMs': row['at'] - report['startedAt'], 'batteryC': float(match.group(1))})
normal_budget = [s for s in searches if s['mode'] == 'ponder-budget'
                 and s['thermal']['stopReason'] == 'ponder-budget' and not s['truncatedByEnd']]
foreground = [s['elapsedMs'] for s in searches if s['mode'] == 'foreground' and not s['truncatedByEnd']]
summary = {
    'ok': bool(report['ok'] and report['complete'] and report['childExited'] and not report.get('error')),
    'version': report['version'], 'variant': report['variant'], 'pid': report['pid'],
    'elapsedMs': report['elapsedMs'], 'requestedThreads': report['requestedThreads'], 'hashMb': report['hashMb'],
    'samples': len(samples), 'searches': len(searches), 'searchModes': dict(Counter(s['mode'] for s in searches)),
    'completedSearchModes': dict(Counter(s['mode'] for s in searches if not s['truncatedByEnd'])),
    'endedByTestDeadline': sum(s['truncatedByEnd'] for s in searches),
    'batteryStartC': report['initial']['batteryC'], 'batteryEndC': battery[-1],
    'batteryMinC': min(battery), 'batteryMaxC': max(battery),
    'batteryRiseC': round(battery[-1] - report['initial']['batteryC'], 2),
    'cpuSampleMinC': min(cpu) if cpu else None, 'cpuSampleMaxC': max(cpu) if cpu else None,
    'cpuSamples': len(cpu), 'firstCpuSampleMs': pc[0]['at'] - report['startedAt'] if pc else None,
    'halBatteryMaxC': max((s['batteryC'] for s in hal_battery), default=None),
    'nullMoves': sum(not bool(re.match(r'^bestmove [a-i][0-9][a-i][0-9]', s['bestmove'])) for s in searches),
    'nativeLevels': dict(Counter(s['native']['level'] for s in samples)),
    'systemStatuses': dict(Counter(s['systemStatus'] for s in samples)),
    'autonomousPonderStops': len(normal_budget),
    'autonomousPonderMinMs': min((s['elapsedMs'] for s in normal_budget), default=None),
    'autonomousPonderMaxMs': max((s['elapsedMs'] for s in normal_budget), default=None),
    'foregroundMedianMs': statistics.median(foreground) if foreground else None,
    'foregroundMinMs': min(foreground) if foreground else None,
    'foregroundMaxMs': max(foreground) if foreground else None,
    'safetyCutoff': report.get('safetyCutoff'), 'error': report.get('error'),
    'sampleError': report.get('sampleError'), 'finalSampleError': report.get('finalSampleError'),
    'externalPower': report['initial']['plugged'], 'batteryStatus': report['initial']['batteryStatus'],
    'childExited': report['childExited'], 'uiInput': report['uiInput'],
    'highTemperatureTransitionsObserved': any(s['native']['rank'] > 0 for s in samples),
    'controlledComparison': False,
}
(directory / 'summary.json').write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding='utf8')
with (directory / 'samples.csv').open('w', encoding='utf-8-sig', newline='') as output:
    writer = csv.writer(output)
    writer.writerow(['elapsed_seconds', 'battery_c', 'android_thermal_status', 'plugin_level', 'active_threads', 'phase'])
    for sample in samples:
        writer.writerow([round(sample['elapsedMs'] / 1000, 3), sample['batteryC'], sample['systemStatus'],
                         sample['native']['level'], sample['native']['threads'], sample['phase']])

import matplotlib
matplotlib.use('Agg')
import matplotlib.pyplot as plt
from matplotlib.font_manager import FontProperties
font_file = Path('C:/Windows/Fonts/msyh.ttc')
font = FontProperties(fname=str(font_file)) if font_file.exists() else None
fig, axes = plt.subplots(3, 1, figsize=(10, 8), sharex=True, gridspec_kw={'height_ratios': [2, 2, 1]})
elapsed = [s['elapsedMs'] / 60000 for s in samples]
axes[0].plot(elapsed, [s['batteryC'] for s in samples], color='#1466aa', linewidth=2, label='电池读数')
axes[0].set_ylabel('电池温度（℃）', fontproperties=font)
axes[0].axhline(40, color='#aa7700', linestyle='--', linewidth=1, label='40℃参考线')
axes[0].legend(prop=font, loc='upper left', fontsize=9)
axes[0].set_ylim(min(battery) - 0.5, max(max(battery) + 1, 40.5))
axes[0].set_title('K40 · 象棋插件 1.1.4 · 10 分钟原生引擎测试', fontproperties=font, fontsize=14)
pc_elapsed = [(s['at'] - report['startedAt']) / 60000 for s in pc if s.get('maxCpuC') is not None]
axes[1].plot(pc_elapsed, cpu, color='#b45e16', marker='.', linewidth=1.5)
axes[1].set_ylabel('CPU 最高采样温度（℃）', fontproperties=font)
axes[2].step(elapsed, [s['native']['rank'] for s in samples], where='post', color='#3a8751')
axes[2].set_ylim(-0.2, 3.2)
axes[2].set_yticks([0, 1, 2, 3], ['正常', '温热', '过热', '严重'])
for label in axes[2].get_yticklabels():
    if font: label.set_fontproperties(font)
axes[2].set_ylabel('插件热状态', fontproperties=font)
axes[2].set_xlabel('测试时间（分钟）', fontproperties=font)
for axis in axes:
    axis.grid(alpha=0.2)
    axis.set_xlim(0, max(10, report['elapsedMs'] / 60000))
fig.text(0.08, 0.01, '2 线程 / 256 MB Hash；外接电源；交替前台和后台；无旧版对照。CPU 每约 30 秒采样。',
         fontproperties=font, fontsize=9, color='#555555')
fig.tight_layout(rect=(0, 0.035, 1, 1))
fig.savefig(directory / 'temperature.png', dpi=160)
plt.close(fig)
print(json.dumps(summary, ensure_ascii=False))
