#!/usr/bin/env node
// Compare two or more bench run JSON files and emit a markdown table.
//
// Usage:
//   node compare.mjs ../../evidence/<ts>-pinned-a-run.json ../../evidence/<ts>-adaptive-run.json
//   node compare.mjs --out ../../evidence/comparison.md <runs...>

import { readFileSync, writeFileSync } from 'node:fs';
import { resolve } from 'node:path';

import {
  BenchError,
  fmtNumber,
  mdTable,
  parseArgs,
  percentile,
  statsOf,
} from './lib.mjs';

const schema = {
  out: { type: 'string', default: '' },
  title: { type: 'string', default: 'ChunkShift benchmark comparison' },
};

function loadRun(path) {
  let data;
  try {
    data = JSON.parse(readFileSync(path, 'utf8'));
  } catch (error) {
    throw new BenchError(`cannot read run JSON ${path}: ${error.message}`);
  }
  if (!data || typeof data !== 'object') throw new BenchError(`${path} is not a run JSON object`);
  if (!data.config || !data.mode) throw new BenchError(`${path} does not look like a ChunkShift bench run (missing config/mode)`);
  return data;
}

function validSamples(run) {
  return (run.samples ?? []).filter((sample) => !sample.error && sample.workers);
}

function pooledWorkerMedians(runs, workerId) {
  return runs.flatMap((run) =>
    validSamples(run)
      .map((sample) => sample.workers?.[workerId]?.msptMedian)
      .filter(Number.isFinite),
  );
}

function pooledP95All(runs) {
  const values = runs.flatMap((run) =>
    validSamples(run).flatMap((sample) =>
      Object.values(sample.workers ?? {})
        .map((worker) => worker.msptMedian)
        .filter(Number.isFinite),
    ),
  );
  return percentile(values, 95);
}

function pooledTimeToPlayable(runs) {
  return runs.flatMap((run) => (run.bots ?? []).map((bot) => bot.timeToPlayableMs).filter(Number.isFinite));
}

function placementsFor(runs) {
  const byWorker = {};
  let other = 0;
  let total = 0;
  for (const run of runs) {
    const counts = run.summary?.placementCounts?.byWorker ?? {};
    for (const [workerId, count] of Object.entries(counts)) {
      byWorker[workerId] = (byWorker[workerId] ?? 0) + (Number(count) || 0);
      total += Number(count) || 0;
    }
    other += Number(run.summary?.placementCounts?.other) || 0;
  }
  return { byWorker, other, total };
}

function loadEntitiesFor(runs) {
  const maxima = runs
    .map((run) => {
      const workerId = run.config?.loadWorker;
      const values = validSamples(run)
        .map((sample) => sample.workers?.[workerId]?.loadEntityCount)
        .filter(Number.isFinite);
      if (values.length) return Math.max(...values);
      return run.summary?.load?.[workerId]?.maxEntityCount ?? null;
    })
    .filter(Number.isFinite);
  return { values: maxima, stats: statsOf(maxima) };
}

function groupByMode(runs) {
  const groups = new Map();
  for (const run of runs) {
    const mode = run.config?.mode ?? run.mode;
    if (!groups.has(mode)) groups.set(mode, []);
    groups.get(mode).push(run);
  }
  return groups;
}

function workerIdsOf(runs) {
  const ids = new Set();
  for (const run of runs) {
    for (const sample of validSamples(run)) for (const id of Object.keys(sample.workers ?? {})) ids.add(id);
    for (const id of Object.keys(run.summary?.placementCounts?.byWorker ?? {})) ids.add(id);
  }
  return [...ids].sort((a, b) => a.localeCompare(b));
}

function placementCell(placements) {
  const parts = Object.entries(placements.byWorker)
    .filter(([, count]) => count > 0)
    .map(([workerId, count]) => `${workerId}: ${count}`);
  if (placements.other > 0) parts.push(`other: ${placements.other}`);
  return parts.length ? parts.join(', ') : 'none';
}

function collectModeMetrics(mode, runs, workerIds) {
  const perWorker = {};
  for (const workerId of workerIds) {
    const values = pooledWorkerMedians(runs, workerId);
    perWorker[workerId] = statsOf(values);
  }
  const ttp = statsOf(pooledTimeToPlayable(runs));
  const placements = placementsFor(runs);
  const load = loadEntitiesFor(runs);
  const valid = runs.reduce((sum, run) => sum + validSamples(run).length, 0);
  const failures = runs.reduce((sum, run) => sum + (run.failures?.length ?? 0), 0);
  return {
    mode,
    runs: runs.length,
    runIndexes: runs.map((run) => run.runIndex),
    bots: runs.reduce((sum, run) => sum + (run.config?.bots ?? 0), 0),
    perWorker,
    p95All: pooledP95All(runs),
    ttp,
    placements,
    load,
    validSamples: valid,
    failures,
    outcomes: runs.map((run) => run.outcome ?? 'UNKNOWN'),
    classifications: [...new Set(runs.map((run) => run.classification?.machineScope ?? 'UNVERIFIED'))],
    clientTypes: [...new Set(runs.map((run) => run.classification?.clientType ?? 'UNVERIFIED'))],
  };
}

function verdict(metricsByMode) {
  const adaptive = metricsByMode.get('adaptive');
  const pinned = [...metricsByMode.entries()].filter(([mode]) => mode === 'pinned-a' || mode === 'pinned-b');
  const lines = [];
  if (!adaptive) {
    lines.push('**Verdict: cannot evaluate adaptive — no adaptive run was supplied.**');
    return lines;
  }
  if (pinned.length === 0) {
    lines.push('**Verdict: cannot evaluate adaptive — no pinned-a or pinned-b run was supplied.**');
    return lines;
  }
  if (!Number.isFinite(adaptive.p95All)) {
    lines.push('**Verdict: adaptive p95 is UNVERIFIED (no valid samples).**');
    return lines;
  }

  const best = pinned
    .filter(([, metric]) => Number.isFinite(metric.p95All))
    .sort((a, b) => a[1].p95All - b[1].p95All)[0];
  if (!best) {
    lines.push('**Verdict: pinned p95 is UNVERIFIED (no valid samples).**');
    return lines;
  }
  const [bestMode, bestMetric] = best;
  const diff = adaptive.p95All - bestMetric.p95All;
  const improved = diff < -0.01;
  const pct = bestMetric.p95All !== 0 ? (diff / bestMetric.p95All) * 100 : null;

  if (improved) {
    lines.push(
      `**Verdict: adaptive improved p95 all-worker MSPT.** ` +
        `Adaptive ${fmtNumber(adaptive.p95All)} ms vs best pinned (${bestMode}) ${fmtNumber(bestMetric.p95All)} ms ` +
        `(${fmtNumber(diff)} ms, ${fmtNumber(pct, 1)}%).`,
    );
  } else {
    lines.push(
      `**Verdict: adaptive DID NOT improve p95 all-worker MSPT.** ` +
        `Adaptive ${fmtNumber(adaptive.p95All)} ms vs best pinned (${bestMode}) ${fmtNumber(bestMetric.p95All)} ms ` +
        `(${diff >= 0 ? '+' : ''}${fmtNumber(diff)} ms, ${fmtNumber(pct, 1)}%).`,
    );
  }

  const adaptiveTtp = adaptive.ttp.median;
  const bestTtp = pinned
    .map(([, metric]) => metric.ttp.median)
    .filter(Number.isFinite)
    .sort((a, b) => a - b)[0];
  if (Number.isFinite(adaptiveTtp) && Number.isFinite(bestTtp)) {
    const ttpDiff = adaptiveTtp - bestTtp;
    lines.push(
      `Time-to-playable: adaptive median ${fmtNumber(adaptiveTtp, 0)} ms vs best pinned ${fmtNumber(bestTtp, 0)} ms ` +
        `(${ttpDiff <= 0 ? '' : '+'}${fmtNumber(ttpDiff, 0)} ms; lower is better).`,
    );
  }

  const adaptivePlacement = adaptive.placements.byWorker;
  const active = Object.entries(adaptivePlacement).filter(([, count]) => count > 0);
  if (active.length === 1) {
    lines.push(
      `Placement note: adaptive put all ${adaptive.placements.total} bot placement(s) on ${active[0][0]}; ` +
        `this is effectively a pinned workload, so credit for improvement may reflect layout rather than adaptation.`,
    );
  } else if (active.length > 1) {
    lines.push(
      `Placement note: adaptive split ${adaptive.placements.total} bot placement(s) as ` +
        `${active.map(([id, count]) => `${id}:${count}`).join(', ')}; compare this against pinned runs before attributing any gain to adaptation.`,
    );
  }

  const badOutcomes = [...metricsByMode.values()].flatMap((metric) =>
    metric.outcomes.filter((outcome) => outcome === 'FAIL').map(() => metric.mode),
  );
  if (badOutcomes.length) {
    lines.push(`**Warning: failed runs are included (${[...new Set(badOutcomes)].join(', ')}); treat the table as diagnostic, not a result.**`);
  }
  return lines;
}

function main() {
  const { values: options, positionals } = parseArgs(process.argv.slice(2), schema);
  if (positionals.length < 2) {
    throw new BenchError('usage: node compare.mjs <run.json> <run.json> [more.json] [--out comparison.md]');
  }
  const runs = positionals.map((path) => ({ ...loadRun(resolve(path)), _file: resolve(path) }));
  const workerIds = workerIdsOf(runs);
  const groups = groupByMode(runs);
  const metricsByMode = new Map();
  for (const [mode, modeRuns] of groups) metricsByMode.set(mode, collectModeMetrics(mode, modeRuns, workerIds));

  const modeOrder = ['pinned-a', 'adaptive', 'pinned-b'];
  const orderedModes = [...metricsByMode.keys()].sort((a, b) => {
    const ai = modeOrder.indexOf(a);
    const bi = modeOrder.indexOf(b);
    return (ai < 0 ? 99 : ai) - (bi < 0 ? 99 : bi) || a.localeCompare(b);
  });

  const lines = [];
  lines.push(`# ${options.title}`);
  lines.push('');
  lines.push('> **BOT HARNESS COMPARISON.** These numbers come from mineflayer protocol bots and the');
  lines.push('> machine scope recorded in each run JSON. No real-player or two-machine claim is made.');
  lines.push('');
  lines.push(`Runs: ${runs.length}; workers seen: ${workerIds.join(', ') || 'UNVERIFIED'}. Lower MSPT / TTP is better.`);
  lines.push('');

  const headers = ['Mode', 'Runs', 'Bots', 'Placement counts'];
  for (const workerId of workerIds) {
    headers.push(`${workerId} median`, `${workerId} p95`);
  }
  headers.push('p95 all workers', 'TTP median (ms)', 'TTP p95 (ms)', 'Load entities', 'Valid samples', 'Failures');
  const rows = orderedModes.map((mode) => {
    const metric = metricsByMode.get(mode);
    const row = [
      mode,
      metric.runs,
      metric.bots,
      placementCell(metric.placements),
    ];
    for (const workerId of workerIds) {
      const stats = metric.perWorker[workerId];
      row.push(fmtNumber(stats.median), fmtNumber(stats.p95));
    }
    row.push(
      fmtNumber(metric.p95All),
      fmtNumber(metric.ttp.median, 0),
      fmtNumber(metric.ttp.p95, 0),
      fmtNumber(metric.load.stats.median, 0),
      metric.validSamples,
      metric.failures,
    );
    return row;
  });
  lines.push(mdTable(headers, rows));
  lines.push('');
  lines.push(
    'Per-worker MSPT is pooled from every 1 s sample in the mode\'s run(s), not copied from the final snapshot. ' +
      'Load entities is the median across runs of each run\'s maximum observed entity count.',
  );
  lines.push('');

  lines.push('## Verdict on adaptive');
  lines.push('');
  lines.push(...verdict(metricsByMode));
  lines.push('');

  lines.push('## Runs');
  lines.push('');
  lines.push(
    mdTable(
      ['File', 'Mode', 'Run', 'Outcome', 'Bots', 'Placements', 'p95 all', 'TTP median', 'Samples', 'Load entities', 'Failures'],
      runs.map((run) => {
        const workerId = run.config?.loadWorker;
        const entities = validSamples(run)
          .map((sample) => sample.workers?.[workerId]?.loadEntityCount)
          .filter(Number.isFinite);
        const maxEntities = entities.length ? Math.max(...entities) : run.summary?.load?.[workerId]?.maxEntityCount;
        return [
          run._file.split(/[\\/]/).pop(),
          run.config?.mode ?? run.mode,
          run.runIndex ?? '-',
          run.outcome ?? 'UNKNOWN',
          run.config?.bots ?? '-',
          placementCell(placementsFor([run])),
          fmtNumber(run.summary?.p95AllWorkers),
          fmtNumber(run.summary?.timeToPlayable?.median, 0),
          run.summary?.validSampleCount ?? 0,
          fmtNumber(maxEntities, 0),
          run.failures?.length ?? 0,
        ];
      }),
    ),
  );
  lines.push('');

  lines.push('## Evidence classification');
  lines.push('');
  for (const metric of metricsByMode.values()) {
    lines.push(
      `- ${metric.mode}: client=${metric.clientTypes.join(', ')}; machineScope=${metric.classifications.join(', ')}; ` +
        `realPlayer=false (harness bots).`,
    );
  }
  lines.push('');
  lines.push('> A real-player result requires a human client. A two-machine result requires the operator to');
  lines.push('> verify the physical setup; `twoMachineVerified` is false in these bot runs.');
  lines.push('');

  const output = `${lines.join('\n')}\n`;
  if (options.out) {
    const outPath = resolve(options.out);
    writeFileSync(outPath, output, 'utf8');
    console.log(`wrote ${outPath}`);
  }
  console.log(output);
}

try {
  main();
} catch (error) {
  console.error(`[compare] ERROR: ${error.message}`);
  process.exitCode = 1;
}
