using System.Net;
using System.Net.Sockets;
using System.Text;
using Concentus;
using Concentus.Enums;

namespace StreamBoxAudio;

/// <summary>
/// One connected phone. Lives as long as its TCP control connection:
/// handshake -> start capture -> encode + send Opus over UDP -> stop when the link dies.
/// </summary>
sealed class ClientSession : IDisposable
{
    const int PingIntervalMs = 2000;
    const int DeadAfterMs = 6000;

    readonly TcpClient _tcp;
    readonly CancellationTokenSource _cts = new();
    readonly object _writeLock = new();
    readonly byte[] _packet = new byte[4 + Protocol.MaxOpusBytes];

    UdpClient? _udp;
    IPEndPoint? _dest;
    IOpusEncoder? _encoder;
    AudioCapture? _capture;
    uint _seq;
    bool _pcm;
    int _rate = 48000;
    int _frameSamples = 480;
    int _pcmPacketSamples = 240;
    int _disposed;

    /// <summary>Raised once the handshake succeeded, with a description like "Pixel 8 (192.168.1.20)".</summary>
    public event Action<string>? Started;
    public event Action? Ended;

    public ClientSession(TcpClient tcp)
    {
        _tcp = tcp;
        _tcp.NoDelay = true;
    }

    public async Task RunAsync()
    {
        try
        {
            var stream = _tcp.GetStream();
            using var reader = new StreamReader(stream, Encoding.UTF8);

            // 1. handshake
            string? hello = await ReadLineAsync(reader, DeadAfterMs);
            var parts = hello?.Split('|');
            if (parts == null || parts.Length < 3 || parts[0] != "HELLO" || !int.TryParse(parts[1], out int udpPort))
                return;
            string phoneName = parts[2].Trim();

            var remote = ((IPEndPoint)_tcp.Client.RemoteEndPoint!).Address;
            if (remote.IsIPv4MappedToIPv6) remote = remote.MapToIPv4();
            _dest = new IPEndPoint(remote, udpPort);

            // The phone may ask for a quality (kbps, 0 = lossless) and sample rate; otherwise use this PC's settings.
            int reqKbps = parts.Length > 3 && int.TryParse(parts[3], out int rk) ? rk : -1;
            int reqRate = parts.Length > 4 && int.TryParse(parts[4], out int rr) ? rr : 0;

            int rate = reqRate > 0 ? reqRate : AppSettings.Current.SampleRate;
            if (Array.IndexOf(Protocol.SampleRates, rate) < 0) rate = 48000;
            int kbps = reqKbps >= 0 ? reqKbps : AppSettings.Current.BitrateKbps;

            // Opus only carries 48/24/16 kHz; 44.1 and 96 kHz are always sent lossless.
            _pcm = kbps <= 0 || !Protocol.OpusSupports(rate);
            _rate = rate;
            _frameSamples = Protocol.FrameSamplesFor(rate);
            _pcmPacketSamples = Protocol.PcmPacketSamples(rate);

            if (!_pcm)
            {
                int cap = rate == 16000 ? 64 : rate == 24000 ? 128 : 510;   // no point spending more than the rate can use
                kbps = Math.Clamp(kbps, 32, cap);
                _encoder = OpusCodecFactory.CreateEncoder(
                    rate, Protocol.Channels, OpusApplication.OPUS_APPLICATION_RESTRICTED_LOWDELAY);
                _encoder.Bitrate = kbps * 1000;
                _encoder.Complexity = 10;   // best quality; a PC has CPU to spare
                _encoder.SignalType = OpusSignal.OPUS_SIGNAL_MUSIC;
            }

            _udp = new UdpClient(AddressFamily.InterNetwork);

            Send($"OK|{Protocol.Clean(AppSettings.Current.EffectiveName)}|{(_pcm ? "pcm" : "opus")}|{(_pcm ? _pcmPacketSamples : _frameSamples)}|{_rate}");

            // 2. start streaming
            _capture = new AudioCapture(_rate);
            _capture.FrameReady += OnFrame;
            _capture.Start();

            Started?.Invoke($"{phoneName} ({remote})  ·  {(_pcm ? "Lossless" : "Opus")} {RateLabel(_rate)}");
            _ = PingLoop();

            // 3. keep the control connection alive until it dies
            while (true)
            {
                string? line = await ReadLineAsync(reader, DeadAfterMs);
                if (line == null || line.StartsWith("BYE")) break;
                // PING and anything else just count as "still alive"
            }
        }
        catch
        {
            // closed, timed out, or audio device failure: all end the session
        }
        finally
        {
            Dispose();
            Ended?.Invoke();
        }
    }

    async Task<string?> ReadLineAsync(StreamReader reader, int timeoutMs)
    {
        using var cts = CancellationTokenSource.CreateLinkedTokenSource(_cts.Token);
        cts.CancelAfter(timeoutMs);
        return await reader.ReadLineAsync(cts.Token);
    }

    async Task PingLoop()
    {
        try
        {
            while (!_cts.IsCancellationRequested)
            {
                await Task.Delay(PingIntervalMs, _cts.Token);
                Send("PING");
            }
        }
        catch (OperationCanceledException) { }
        catch { Dispose(); }
    }

    void Send(string line)
    {
        var bytes = Encoding.UTF8.GetBytes(line + "\n");
        lock (_writeLock)
        {
            _tcp.GetStream().Write(bytes, 0, bytes.Length);
        }
    }

    void OnFrame(short[] pcm)
    {
        var encoder = _encoder;
        var udp = _udp;
        var dest = _dest;
        if (_disposed != 0 || udp == null || dest == null) return;

        try
        {
            if (_pcm)
            {
                // Lossless: send the raw 16-bit samples, split so each packet stays under the Wi-Fi MTU.
                int bytesPer = _pcmPacketSamples * Protocol.Channels * 2;
                int frameBytes = _frameSamples * Protocol.Channels * 2;
                for (int off = 0; off < frameBytes; off += bytesPer)
                {
                    BitConverter.TryWriteBytes(_packet.AsSpan(0, 4), _seq++);
                    Buffer.BlockCopy(pcm, off, _packet, 4, bytesPer);
                    udp.Send(_packet, 4 + bytesPer, dest);
                }
                return;
            }

            if (encoder == null) return;
            int n = encoder.Encode(pcm, _frameSamples, _packet.AsSpan(4), Protocol.MaxOpusBytes);
            if (n <= 0) return;
            BitConverter.TryWriteBytes(_packet.AsSpan(0, 4), _seq++);
            udp.Send(_packet, 4 + n, dest);
        }
        catch
        {
            // transient network or encoder error: drop this frame, keep streaming
        }
    }

    static string RateLabel(int rate) =>
        rate % 1000 == 0 ? $"{rate / 1000} kHz" : $"{rate / 1000.0:0.#} kHz";

    public void Dispose()
    {
        if (Interlocked.Exchange(ref _disposed, 1) == 1) return;

        _cts.Cancel();
        try { _capture?.Dispose(); } catch { }   // joins the capture thread: no frames after this
        try { _tcp.Close(); } catch { }
        try { _udp?.Dispose(); } catch { }
        try { _encoder?.Dispose(); } catch { }
    }
}
