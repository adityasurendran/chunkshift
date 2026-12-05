using System.Collections.Concurrent;
using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;
using Terraria;
using Terraria.DataStructures;
using Terraria.ID;
using TerrariaApi.Server;
using TShockAPI;

namespace ChunkShift.Terraria;

[ApiVersion(2, 1)]
public sealed class ChunkShiftTerraria : TerrariaPlugin
{
    private readonly int capacity = EnvInt("CHUNKSHIFT_TERRARIA_CAPACITY", 8);
    private readonly int statusPort = EnvInt("CHUNKSHIFT_TERRARIA_PORT", 7781);
    private readonly string workerId = Environment.GetEnvironmentVariable("CHUNKSHIFT_TERRARIA_WORKER_ID") ?? "terraria-a";
    private readonly string serverName = Environment.GetEnvironmentVariable("CHUNKSHIFT_TERRARIA_SERVER_NAME") ?? "terraria-a";
    private readonly string token = Environment.GetEnvironmentVariable("CHUNKSHIFT_WORKER_TOKEN") ?? "";
    // Terraria culls NPCs that have no player within range. A benchmark worker
    // has no client, so an optional phantom anchor player keeps the load alive.
    private readonly bool anchorPlayer = Environment.GetEnvironmentVariable("CHUNKSHIFT_TERRARIA_ANCHOR") == "1";
    private readonly ConcurrentQueue<Action> mainThreadQueue = new();
    private readonly object stateLock = new();
    private readonly double[] tickWindow = new double[100];
    private readonly double[] updateWindow = new double[100];
    private readonly double[] cpuWindow = new double[20];
    private int tickIndex;
    private int tickCount;
    private int updateIndex;
    private int updateCount;
    private int cpuIndex;
    private int cpuCount;
    private readonly System.Diagnostics.Process self = System.Diagnostics.Process.GetCurrentProcess();
    private long cpuLastMs;
    private long cpuLastAtMs;
    private double cpuMsPerSec;
    private double cpuMsPerUpdate;
    private int tpsTicks;
    private long tpsSecond;
    private double tps;
    private long lastUpdate;
    private bool loadActive;
    private long loadEndsAt;
    private int requestedMobs;
    private int loadPeakEntities;
    private long loadDiagTick;
    private readonly HashSet<int> loadSlots = new();
    private string lastCommand = "";
    private TcpListener listener;
    private CancellationTokenSource cancel;

    public ChunkShiftTerraria(Main game) : base(game)
    {
    }

    public override string Name => "ChunkShiftTerraria";
    public override Version Version => new Version(0, 1, 0);
    public override string Author => "ChunkShift";
    public override string Description => "TShock worker telemetry and bounded load endpoint for ChunkShift.";

    public override void Initialize()
    {
        // Terraria/TShock can idle the world update loop with no connected
        // players. The benchmark worker must tick without a player so the
        // synthetic load is measurable. The public property is read-only in
        // this TShock build, so set its backing field if necessary.
        try
        {
            var prop = typeof(ServerApi).GetProperty("ForceUpdate",
                System.Reflection.BindingFlags.Public | System.Reflection.BindingFlags.Static);
            var setter = prop?.GetSetMethod(true);
            if (setter != null)
            {
                setter.Invoke(null, new object[] { true });
            }
            else
            {
                var field = typeof(ServerApi).GetField("ForceUpdate",
                    System.Reflection.BindingFlags.NonPublic | System.Reflection.BindingFlags.Static)
                    ?? typeof(ServerApi).GetField("<ForceUpdate>k__BackingField",
                        System.Reflection.BindingFlags.NonPublic | System.Reflection.BindingFlags.Static);
                field?.SetValue(null, true);
            }
        }
        catch (Exception e)
        {
            TShock.Log.ConsoleError($"[ChunkShift] could not force updates: {e.Message}");
        }
        ServerApi.Hooks.GameUpdate.Register(this, OnGameUpdate);
        ServerApi.Hooks.ServerJoin.Register(this, OnJoin);
        ServerApi.Hooks.ServerLeave.Register(this, OnLeave);
        tpsSecond = Environment.TickCount64;
        try
        {
            // ProfilerManager feeds us the real game-update processing time;
            // the 60 fps loop caps wall-clock intervals near 16.7 ms so the
            // interval alone cannot show load. This is the actual work time.
            ServerApi.Profiler.Attach(new UpdateProfiler(this));
            TShock.Log.ConsoleInfo("[ChunkShift] attached server update profiler");
        }
        catch (Exception e)
        {
            TShock.Log.ConsoleError($"[ChunkShift] could not attach profiler: {e.Message}");
        }
        cancel = new CancellationTokenSource();
        listener = new TcpListener(IPAddress.Any, statusPort);
        listener.Start();
        _ = Task.Run(() => AcceptLoop(cancel.Token));
        TShock.Log.ConsoleInfo($"[ChunkShift] Terraria worker {workerId} status on :{statusPort} (token {(token.Length == 0 ? "off" : "set")})");
    }

    private void OnGameUpdate(EventArgs args)
    {
        // Terraria's GamePostUpdate hook is not reliably delivered by all
        // TShock/OTAPI builds. Measure the update-to-update interval instead:
        // idle ~16.7 ms at 60 updates/s, rising when the world is loaded.
        long nowTick = Stopwatch.GetTimestamp();
        if (lastUpdate != 0)
        {
            double intervalMs = (nowTick - lastUpdate) * 1000.0 / Stopwatch.Frequency;
            lock (stateLock)
            {
                tickWindow[tickIndex] = intervalMs;
                tickIndex = (tickIndex + 1) % tickWindow.Length;
                if (tickCount < tickWindow.Length) tickCount++;
                tpsTicks++;
                long now = Environment.TickCount64;
                if (now - tpsSecond >= 1000)
                {
                    tps = tpsTicks * 1000.0 / Math.Max(1, now - tpsSecond);
                    tpsTicks = 0;
                    tpsSecond = now;
                }
            }
        }
        lastUpdate = nowTick;
        SampleCpu();

        while (mainThreadQueue.TryDequeue(out var action))
        {
            try { action(); }
            catch (Exception e) { TShock.Log.ConsoleError($"[ChunkShift] queued action failed: {e}"); }
        }
        if (loadActive && Environment.TickCount64 >= loadEndsAt)
        {
            loadActive = false;
            requestedMobs = 0;
            loadSlots.Clear();
            RunCommand("/butcher");
        }
        else if (loadActive)
        {
            MaintainLoad();
        }
    }

    /// <summary>
    /// Holds the synthetic entity count for the whole load window. Terraria
    /// culls NPCs that are not near a player (there are no players on a
    /// benchmark worker), so the first spawn decays within a second. Topping
    /// up plus pinning timeLeft keeps a real, ticking entity population so the
    /// measured update time reflects sustained load rather than a one-frame
    /// spawn spike.
    /// </summary>
    private void MaintainLoad()
    {
        if (anchorPlayer)
        {
            AnchorPlayerAtSpawn();
        }
        // Drop slots the engine has despawned or reused for something else.
        loadSlots.RemoveWhere(slot => slot < 0 || slot >= Main.npc.Length
            || Main.npc[slot] == null || !Main.npc[slot].active);
        foreach (int slot in loadSlots)
        {
            Main.npc[slot].timeLeft = 3600;
        }
        int alive = loadSlots.Count;
        if (alive > loadPeakEntities) loadPeakEntities = alive;
        if (alive < requestedMobs)
        {
            int deficit = Math.Min(requestedMobs - alive, 100);
            SpawnSlimes(deficit, incremental: true);
        }
        loadDiagTick++;
        if (loadDiagTick % 60 == 0)
        {
            int sampleSlot = loadSlots.Count > 0 ? loadSlots.First() : -1;
            string sample = sampleSlot >= 0
                ? $"npc[{sampleSlot}] active={Main.npc[sampleSlot].active} timeLeft={Main.npc[sampleSlot].timeLeft} x={Main.npc[sampleSlot].position.X:0} y={Main.npc[sampleSlot].position.Y:0}"
                : "none";
            TShock.Log.ConsoleInfo($"[ChunkShift] load alive={alive}/{requestedMobs} peak={loadPeakEntities} {sample}");
        }
    }

    private void OnJoin(JoinEventArgs args)
    {
        TShock.Log.ConsoleInfo($"[ChunkShift] player joined: {args.Who}");
    }

    private void OnLeave(LeaveEventArgs args)
    {
        TShock.Log.ConsoleInfo($"[ChunkShift] player left: {args.Who}");
    }

    private (double mean, double median, double p95) SnapshotTicks()
    {
        lock (stateLock)
        {
            if (tickCount == 0) return (0, 0, 0);
            double[] copy = new double[tickCount];
            Array.Copy(tickWindow, copy, tickCount);
            Array.Sort(copy);
            double sum = 0;
            foreach (double value in copy) sum += value;
            double median = Percentile(copy, 0.50);
            double p95 = Percentile(copy, 0.95);
            return (sum / copy.Length, median, p95);
        }
    }

    private static double Percentile(double[] sorted, double p)
    {
        if (sorted.Length == 1) return sorted[0];
        double rank = p * (sorted.Length - 1);
        int lo = (int)Math.Floor(rank);
        int hi = (int)Math.Ceiling(rank);
        if (lo == hi) return sorted[lo];
        double w = rank - lo;
        return sorted[lo] * (1 - w) + sorted[hi] * w;
    }

    // Called by the attached IProfiler with the real game-update time.
    private void RecordUpdate(TimeSpan processingTime)
    {
        double ms = processingTime.TotalMilliseconds;
        lock (stateLock)
        {
            updateWindow[updateIndex] = ms;
            updateIndex = (updateIndex + 1) % updateWindow.Length;
            if (updateCount < updateWindow.Length) updateCount++;
        }
    }

    /// <summary>
    /// CPU time is not capped by the 60 fps loop, so it is the honest signal
    /// that entity load increases the server's work per update. Sampled once
    /// per second; cpuMsPerUpdate divides by the observed update rate.
    /// </summary>
    private void SampleCpu()
    {
        long now = Environment.TickCount64;
        if (cpuLastAtMs == 0)
        {
            self.Refresh();
            cpuLastMs = (long)self.TotalProcessorTime.TotalMilliseconds;
            cpuLastAtMs = now;
            return;
        }
        long dt = now - cpuLastAtMs;
        if (dt < 1000) return;
        self.Refresh();
        long total = (long)self.TotalProcessorTime.TotalMilliseconds;
        cpuMsPerSec = (total - cpuLastMs) * 1000.0 / dt;
        cpuMsPerUpdate = cpuMsPerSec / Math.Max(1.0, tps);
        cpuLastMs = total;
        cpuLastAtMs = now;
        lock (stateLock)
        {
            cpuWindow[cpuIndex] = cpuMsPerUpdate;
            cpuIndex = (cpuIndex + 1) % cpuWindow.Length;
            if (cpuCount < cpuWindow.Length) cpuCount++;
        }
    }

    private (double mean, double median, double p95, int count) SnapshotCpuPerUpdate()
    {
        lock (stateLock)
        {
            if (cpuCount == 0) return (0, 0, 0, 0);
            double[] copy = new double[cpuCount];
            Array.Copy(cpuWindow, copy, cpuCount);
            Array.Sort(copy);
            double sum = 0;
            foreach (double value in copy) sum += value;
            return (sum / copy.Length, Percentile(copy, 0.50), Percentile(copy, 0.95), cpuCount);
        }
    }

    private (double mean, double median, double p95, int count) SnapshotUpdates()
    {
        lock (stateLock)
        {
            if (updateCount == 0) return (0, 0, 0, 0);
            double[] copy = new double[updateCount];
            Array.Copy(updateWindow, copy, updateCount);
            Array.Sort(copy);
            double sum = 0;
            foreach (double value in copy) sum += value;
            return (sum / copy.Length, Percentile(copy, 0.50), Percentile(copy, 0.95), updateCount);
        }
    }

    /// <summary>Receives real per-update processing time from Terraria's profiler.</summary>
    private sealed class UpdateProfiler : IProfiler
    {
        private readonly ChunkShiftTerraria plugin;
        public UpdateProfiler(ChunkShiftTerraria plugin) => this.plugin = plugin;
        public string Name => "ChunkShift";
        public void Detach() { }
        public void InputServerInitTime(TimeSpan processingTime) { }
        public void InputServerWorldLoadTime(TimeSpan processingTime) { }
        public void InputServerWorldSaveTime(TimeSpan processingTime) { }
        public void InputServerGameUpdateTime(TimeSpan processingTime) =>
            plugin.RecordUpdate(processingTime);
        public void InputServerGameUpdateTimeWithoutHooks(TimeSpan processingTime) =>
            plugin.RecordUpdate(processingTime);
        public void InputPluginInitTime(TerrariaPlugin plugin, TimeSpan processingTime) { }
        public void InputPluginHandlerTime(TerrariaPlugin plugin, string hookName, TimeSpan processingTime) { }
        public void InputPluginCustomProcessingTime(TerrariaPlugin plugin, string operation, TimeSpan processingTime) { }
        public void InputPluginHandlerExceptionThrown(TerrariaPlugin plugin, string hookName, Exception exception) { }
        public void InputPluginUnloadTime(TerrariaPlugin plugin, TimeSpan processingTime) { }
    }

    private void RunCommand(string command)
    {
        lastCommand = command;
        var result = Commands.HandleCommand(TSPlayer.Server, command);
        TShock.Log.ConsoleInfo($"[ChunkShift] command {command} -> {result}");
    }

    private void AcceptLoop(CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            TcpClient client;
            try { client = listener.AcceptTcpClient(); }
            catch { break; }
            _ = Task.Run(() => HandleClient(client));
        }
    }

    private async Task HandleClient(TcpClient client)
    {
        using (client)
        {
            try
            {
                client.NoDelay = true;
                using NetworkStream stream = client.GetStream();
                byte[] buffer = new byte[65536];
                int length = 0;
                while (length < buffer.Length)
                {
                    int read = await stream.ReadAsync(buffer.AsMemory(length, buffer.Length - length));
                    if (read == 0) break;
                    length += read;
                    string soFar = Encoding.UTF8.GetString(buffer, 0, length);
                    if (soFar.Contains("\r\n\r\n")) break;
                }
                string headers = Encoding.UTF8.GetString(buffer, 0, length);
                string[] lines = headers.Split("\r\n");
                string[] request = lines[0].Split(' ');
                string method = request.Length > 0 ? request[0] : "GET";
                string path = request.Length > 1 ? request[1] : "/";
                int contentLength = 0;
                foreach (string line in lines)
                {
                    if (line.StartsWith("Content-Length:", StringComparison.OrdinalIgnoreCase))
                        int.TryParse(line.Split(':', 2)[1].Trim(), out contentLength);
                }
                int headerEnd = headers.IndexOf("\r\n\r\n", StringComparison.Ordinal);
                byte[] body = Array.Empty<byte>();
                if (headerEnd >= 0)
                {
                    int already = length - (headerEnd + 4);
                    var ms = new MemoryStream();
                    if (already > 0) ms.Write(buffer, headerEnd + 4, already);
                    int remaining = contentLength - already;
                    if (remaining > 0)
                    {
                        byte[] more = new byte[remaining];
                        int got = 0;
                        while (got < remaining)
                        {
                            int n = await stream.ReadAsync(more.AsMemory(got, remaining - got));
                            if (n == 0) break;
                            got += n;
                        }
                        ms.Write(more, 0, got);
                    }
                    body = ms.ToArray();
                }

                if (!Authorized(headers))
                {
                    await WriteJson(stream, 401, new { error = "missing or invalid X-ChunkShift-Token" });
                    return;
                }

                if (method == "GET" && path == "/health")
                {
                    await WriteJson(stream, 200, new { ok = true, platform = "terraria-tshock" });
                    return;
                }
                if (method == "GET" && path == "/status")
                {
                    var ticks = SnapshotTicks();
                    var updates = SnapshotUpdates();
                    var cpuUpd = SnapshotCpuPerUpdate();
                    bool haveProfiler = updates.count > 0;
                    bool haveCpu = cpuUpd.count > 0;
                    double msptMean = haveProfiler ? updates.mean : (haveCpu ? cpuUpd.mean : ticks.mean);
                    double msptMedian = haveProfiler ? updates.median : (haveCpu ? cpuUpd.median : ticks.median);
                    double msptP95 = haveProfiler ? updates.p95 : (haveCpu ? cpuUpd.p95 : ticks.p95);
                    string msptSource = haveProfiler ? "profiler" : (haveCpu ? "cpu-time" : "tick-interval");
                    var session = new
                    {
                        workerId,
                        label = "Terraria TShock Worker",
                        machine = Environment.MachineName,
                        serverName,
                        platform = "terraria-tshock",
                        minecraftVersion = "",
                        paperVersion = "",
                        javaVersion = "",
                        os = Environment.OSVersion.ToString(),
                        arch = System.Runtime.InteropServices.RuntimeInformation.OSArchitecture.ToString(),
                        availableProcessors = Environment.ProcessorCount,
                        maxMemoryMb = GC.GetGCMemoryInfo().TotalAvailableMemoryBytes / 1024 / 1024,
                        capacity,
                        activeSessions = ActivePlayers(),
                        tps,
                        msptMean = Math.Round(msptMean, 3),
                        msptMedian = Math.Round(msptMedian, 3),
                        msptP95 = Math.Round(msptP95, 3),
                        windowTicks = haveProfiler ? updates.count : (haveCpu ? cpuUpd.count : tickCount),
                        profilerAttached = haveProfiler,
                        profilerSamples = updates.count,
                        msptSource,
                        wallMsptMedian = Math.Round(ticks.median, 3),
                        cpuMsPerSecond = Math.Round(cpuMsPerSec, 3),
                        cpuMsPerUpdate = Math.Round(cpuMsPerUpdate, 4),
                        cpuPercentOfOneCore = Math.Round(cpuMsPerSec / 10.0, 2),
                        arenaLoaded = true,
                        arenaChunksLoaded = 1,
                        loadActive,
                        loadEntityCount = loadActive ? LoadAlive() : 0,
                        loadPeakEntities,
                        loadRemainingMs = loadActive ? Math.Max(0, loadEndsAt - Environment.TickCount64) : 0,
                        anchorPlayer,
                        mirrorEnabled = false,
                        mirrorReady = false,
                        mirrorDecisionCount = 0,
                        mirrorLatestSeq = 0,
                        mirrorDbSizeBytes = 0,
                        uptimeSec = Environment.TickCount64 / 1000,
                        reportedAtEpochMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
                        lastCommand
                    };
                    await WriteJson(stream, 200, session);
                    return;
                }
                if (method == "POST" && path == "/admin/load")
                {
                    using JsonDocument doc = JsonDocument.Parse(body.Length == 0 ? "{}"u8.ToArray() : body);
                    int mobs = doc.RootElement.TryGetProperty("mobs", out var m) ? m.GetInt32() : 40;
                    int seconds = doc.RootElement.TryGetProperty("seconds", out var s) ? s.GetInt32() : 30;
                    if (mobs < 1 || mobs > 2000 || seconds < 1 || seconds > 3600)
                    {
                        await WriteJson(stream, 400, new { error = "mobs 1..2000, seconds 1..3600" });
                        return;
                    }
                    mainThreadQueue.Enqueue(() =>
                    {
                        RunCommand("/butcher");
                        loadSlots.Clear();
                        loadPeakEntities = 0;
                        loadDiagTick = 0;
                        loadActive = true;
                        requestedMobs = mobs;
                        loadEndsAt = Environment.TickCount64 + seconds * 1000L;
                        SpawnSlimes(mobs);
                    });
                    await WriteJson(stream, 202, new { scheduled = true, mobs, seconds });
                    return;
                }
                if (method == "POST" && path == "/admin/reset")
                {
                    mainThreadQueue.Enqueue(() =>
                    {
                        loadActive = false;
                        requestedMobs = 0;
                        loadSlots.Clear();
                        RunCommand("/butcher");
                    });
                    await WriteJson(stream, 202, new { ok = true, scheduled = true });
                    return;
                }
                await WriteJson(stream, 404, new { error = "not found", path });
            }
            catch (Exception e)
            {
                try
                {
                    using NetworkStream stream = client.GetStream();
                    await WriteJson(stream, 500, new { error = e.Message });
                }
                catch { }
            }
        }
    }

    private bool Authorized(string headers)
    {
        if (string.IsNullOrWhiteSpace(token)) return true;
        foreach (string line in headers.Split("\r\n"))
        {
            if (line.StartsWith("X-ChunkShift-Token:", StringComparison.OrdinalIgnoreCase))
                return line.Split(':', 2)[1].Trim() == token;
        }
        return false;
    }

    private void AnchorPlayerAtSpawn()
    {
        try
        {
            var p = Main.player[0];
            if (p == null) return;
            p.active = true;
            p.dead = false;
            p.ghost = false;
            if (p.statLife <= 0) p.statLife = 100;
            if (p.statMana <= 0) p.statMana = 20;
            p.position.X = Main.spawnTileX * 16f;
            p.position.Y = (Main.spawnTileY - 8) * 16f;
        }
        catch (Exception e)
        {
            TShock.Log.ConsoleError($"[ChunkShift] anchor player failed: {e.Message}");
        }
    }

    private void SpawnSlimes(int mobs, bool incremental = false)
    {
        int centerX = Main.spawnTileX;
        int centerY = Main.spawnTileY;
        int spawned = 0;
        for (int i = 0; i < mobs; i++)
        {
            // Spread across a ring so the engine does not resolve 40 NPCs out
            // of one tile; each tries a few heights to find open air.
            int gx = centerX + ((i % 15) - 7) * 4 + (incremental ? 2 : 0);
            int gy = centerY - 8 - (i / 15) * 2;
            int x = gx * 16;
            int y = gy * 16;
            try
            {
                int index = NPC.NewNPC(new EntitySource_SpawnNPC(), x, y, NPCID.BlueSlime);
                if (index >= 0 && index < Main.npc.Length && Main.npc[index].active)
                {
                    Main.npc[index].timeLeft = 3600;
                    loadSlots.Add(index);
                    spawned++;
                }
            }
            catch (Exception e)
            {
                TShock.Log.ConsoleError($"[ChunkShift] spawn failed at {i}: {e.Message}");
                break;
            }
        }
        lastCommand = $"spawn {spawned}/{mobs} slimes";
        TShock.Log.ConsoleInfo($"[ChunkShift] load spawned {spawned}/{mobs} slimes (incremental={incremental})");
    }

    private int ActivePlayers() => TShock.Players.Count(p => p is { Active: true });

    private int LoadAlive()
    {
        int alive = 0;
        foreach (int slot in loadSlots)
        {
            if (slot >= 0 && slot < Main.npc.Length && Main.npc[slot] != null && Main.npc[slot].active)
                alive++;
        }
        return alive;
    }

    private static async Task WriteJson(NetworkStream stream, int status, object payload)
    {
        byte[] body = JsonSerializer.SerializeToUtf8Bytes(payload);
        string reason = status switch { 200 => "OK", 202 => "Accepted", 400 => "Bad Request", 401 => "Unauthorized", 404 => "Not Found", _ => "Error" };
        string head = $"HTTP/1.1 {status} {reason}\r\nContent-Type: application/json\r\nContent-Length: {body.Length}\r\nConnection: close\r\n\r\n";
        byte[] headBytes = Encoding.ASCII.GetBytes(head);
        await stream.WriteAsync(headBytes);
        await stream.WriteAsync(body);
        await stream.FlushAsync();
    }

    private static int EnvInt(string name, int fallback)
    {
        string raw = Environment.GetEnvironmentVariable(name);
        return int.TryParse(raw, out int value) ? value : fallback;
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing)
        {
            cancel?.Cancel();
            listener?.Stop();
            ServerApi.Hooks.GameUpdate.Deregister(this, OnGameUpdate);
            ServerApi.Hooks.ServerJoin.Deregister(this, OnJoin);
            ServerApi.Hooks.ServerLeave.Deregister(this, OnLeave);
        }
        base.Dispose(disposing);
    }
}
