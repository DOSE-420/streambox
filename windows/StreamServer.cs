using System.Net;
using System.Net.Sockets;
using System.Text;

namespace StreamBoxAudio;

/// <summary>
/// Accepts phones on the TCP control port, advertises this PC on the LAN,
/// and runs at most one streaming session at a time (a new phone replaces the old one).
/// </summary>
sealed class StreamServer : IDisposable
{
    readonly CancellationTokenSource _cts = new();
    readonly TcpListener _listener = new(IPAddress.Any, Protocol.ControlPort);
    readonly object _gate = new();
    ClientSession? _current;

    /// <summary>Description of the connected phone, or null when nobody is connected.</summary>
    public string? ActiveClient { get; private set; }
    public event Action<string?>? ActiveClientChanged;

    public void Start()
    {
        _listener.Start(); // throws if the port is taken
        _ = Task.Run(() => AcceptLoop(_cts.Token));
        _ = Task.Run(() => BeaconLoop(_cts.Token));
    }

    public void DisconnectClient()
    {
        ClientSession? s;
        lock (_gate)
        {
            s = _current;
            _current = null;
            ActiveClient = null;
        }
        s?.Dispose();
        ActiveClientChanged?.Invoke(null);
    }

    async Task AcceptLoop(CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            TcpClient tcp;
            try
            {
                tcp = await _listener.AcceptTcpClientAsync(ct);
            }
            catch (OperationCanceledException) { return; }
            catch (ObjectDisposedException) { return; }
            catch
            {
                await Task.Delay(500, CancellationToken.None);
                continue;
            }

            var session = new ClientSession(tcp);
            session.Started += description =>
            {
                bool current;
                lock (_gate)
                {
                    current = ReferenceEquals(_current, session);
                    if (current) ActiveClient = description;
                }
                if (current) ActiveClientChanged?.Invoke(description);
            };
            session.Ended += () =>
            {
                bool current;
                lock (_gate)
                {
                    current = ReferenceEquals(_current, session);
                    if (current)
                    {
                        _current = null;
                        ActiveClient = null;
                    }
                }
                if (current) ActiveClientChanged?.Invoke(null);
            };

            ClientSession? old;
            lock (_gate)
            {
                old = _current;
                _current = session;
            }
            old?.Dispose();

            _ = session.RunAsync();
        }
    }

    async Task BeaconLoop(CancellationToken ct)
    {
        using var udp = new UdpClient { EnableBroadcast = true };

        while (!ct.IsCancellationRequested)
        {
            string name = Protocol.Clean(AppSettings.Current.EffectiveName);
            byte[] msg = Encoding.UTF8.GetBytes($"{Protocol.BeaconPrefix}|{name}|{Protocol.ControlPort}");

            foreach (var target in Protocol.BroadcastTargets())
            {
                try { udp.Send(msg, msg.Length, new IPEndPoint(target, Protocol.DiscoveryPort)); }
                catch { /* interface went away; try again next second */ }
            }

            try { await Task.Delay(1000, ct); }
            catch (OperationCanceledException) { return; }
        }
    }

    public void Dispose()
    {
        _cts.Cancel();
        try { _listener.Stop(); } catch { }
        ClientSession? s;
        lock (_gate)
        {
            s = _current;
            _current = null;
        }
        s?.Dispose();
    }
}
