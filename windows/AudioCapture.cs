using System.Runtime.InteropServices;
using NAudio.CoreAudioApi;
using NAudio.Wave;
using NAudio.Wave.SampleProviders;

namespace StreamBoxAudio;

/// <summary>
/// WASAPI loopback capture tuned for latency.
/// NAudio's stock WasapiLoopbackCapture uses a 100 ms buffer and sleeps ~50 ms between reads,
/// which adds tens of milliseconds of delay to every sample. This version uses a 20 ms buffer
/// with event-driven delivery (data arrives the moment Windows' audio engine produces it,
/// every ~10 ms) and falls back to 10 ms polling if event-driven loopback is not supported.
/// </summary>
sealed class LowLatencyLoopback : WasapiCapture
{
    public LowLatencyLoopback(MMDevice device, bool eventSync) : base(device, eventSync, 20) { }

    protected override AudioClientStreamFlags GetAudioClientStreamFlags() =>
        AudioClientStreamFlags.Loopback | base.GetAudioClientStreamFlags();
}

/// <summary>
/// Captures whatever Windows is playing on the default output device and delivers it as
/// exact 10 ms frames of 16-bit stereo PCM at the requested sample rate.
///
/// Loopback capture produces no data while nothing is playing, which would starve the
/// phone. A silent stream is therefore rendered to the same device to keep the capture
/// running continuously. If the default output device changes (headphones plugged in,
/// etc.) the capture restarts itself.
/// </summary>
sealed class AudioCapture : IDisposable
{
    [DllImport("avrt.dll", CharSet = CharSet.Unicode)]
    static extern IntPtr AvSetMmThreadCharacteristics(string taskName, ref uint taskIndex);

    /// <summary>Raised on the capture thread. The array is reused: consume it immediately.</summary>
    public event Action<short[]>? FrameReady;

    readonly object _gate = new();
    volatile bool _running;
    WasapiCapture? _capture;
    WasapiOut? _keepAlive;
    ManualResetEventSlim? _stopped;

    readonly int _rate;
    readonly byte[] _frameBytes;
    readonly short[] _frame;
    int _filled;

    /// <param name="sampleRate">Output rate in Hz. Frames are always 10 ms long.</param>
    public AudioCapture(int sampleRate)
    {
        _rate = sampleRate;
        _frameBytes = new byte[Protocol.FrameBytesFor(sampleRate)];
        _frame = new short[Protocol.FrameSamplesFor(sampleRate) * Protocol.Channels];
    }

    public void Start()
    {
        lock (_gate)
        {
            if (_running) return;
            _running = true;
            try { StartInternal(); }
            catch { _running = false; StopInternal(); throw; }
        }
    }

    public void Stop()
    {
        lock (_gate)
        {
            _running = false;
            StopInternal();
        }
    }

    public void Dispose() => Stop();

    void StartInternal()
    {
        var device = WasapiLoopbackCapture.GetDefaultLoopbackCaptureDevice();
        try
        {
            StartWith(device, eventSync: true);
        }
        catch
        {
            StopInternal();
            StartWith(device, eventSync: false); // older Windows: poll every 10 ms instead
        }
    }

    void StartWith(MMDevice device, bool eventSync)
    {
        var capture = new LowLatencyLoopback(device, eventSync);
        var stopped = new ManualResetEventSlim(false);
        var buffer = new BufferedWaveProvider(capture.WaveFormat)
        {
            ReadFully = false,
            DiscardOnBufferOverflow = true,
            BufferDuration = TimeSpan.FromMilliseconds(200)
        };

        // device format (usually 32-bit float, 48 or 44.1 kHz) -> 48 kHz stereo 16-bit
        ISampleProvider samples = buffer.ToSampleProvider();
        if (samples.WaveFormat.SampleRate != _rate)
            samples = new WdlResamplingSampleProvider(samples, _rate);
        if (samples.WaveFormat.Channels == 1)
            samples = new MonoToStereoSampleProvider(samples);
        else if (samples.WaveFormat.Channels > 2)
            samples = new MultiplexingSampleProvider(new[] { samples }, 2); // front left/right only
        IWaveProvider pcm16 = new SampleToWaveProvider16(samples);

        _filled = 0;
        bool boosted = false;

        capture.DataAvailable += (_, e) =>
        {
            if (!boosted)
            {
                // Ask Windows to schedule this thread like a pro-audio thread (it keeps running under game load).
                boosted = true;
                try { uint idx = 0; AvSetMmThreadCharacteristics("Pro Audio", ref idx); } catch { }
                try { Thread.CurrentThread.Priority = ThreadPriority.Highest; } catch { }
            }

            buffer.AddSamples(e.Buffer, 0, e.BytesRecorded);

            int read;
            while ((read = pcm16.Read(_frameBytes, _filled, _frameBytes.Length - _filled)) > 0)
            {
                _filled += read;
                if (_filled == _frameBytes.Length)
                {
                    _filled = 0;
                    Buffer.BlockCopy(_frameBytes, 0, _frame, 0, _frameBytes.Length);
                    FrameReady?.Invoke(_frame);
                }
            }
        };

        // NOTE: must not take _gate here: Stop() holds it while waiting for this event.
        capture.RecordingStopped += (_, _) =>
        {
            stopped.Set();
            if (_running) Task.Run(() => HandleUnexpectedStop(capture));
        };

        WasapiOut? keepAlive = null;
        try
        {
            keepAlive = new WasapiOut(AudioClientShareMode.Shared, 100);
            keepAlive.Init(new SilenceProvider(capture.WaveFormat));
            keepAlive.Play();
        }
        catch
        {
            keepAlive?.Dispose();
            keepAlive = null; // capture still works while audio is playing
        }

        try
        {
            capture.StartRecording(); // throws here if this mode is unsupported
        }
        catch
        {
            try { keepAlive?.Stop(); keepAlive?.Dispose(); } catch { }
            try { capture.Dispose(); } catch { }
            throw;
        }

        _capture = capture;
        _keepAlive = keepAlive;
        _stopped = stopped;
    }

    void StopInternal()
    {
        var capture = _capture;
        var keepAlive = _keepAlive;
        var stopped = _stopped;
        _capture = null;
        _keepAlive = null;
        _stopped = null;

        try { capture?.StopRecording(); } catch { }
        try { stopped?.Wait(500); } catch { }   // let the capture thread finish so no frame arrives after we return
        try { capture?.Dispose(); } catch { }
        try { keepAlive?.Stop(); } catch { }
        try { keepAlive?.Dispose(); } catch { }
    }

    async void HandleUnexpectedStop(WasapiCapture stopped)
    {
        lock (_gate)
        {
            if (!_running || !ReferenceEquals(_capture, stopped)) return;
        }

        // Default device probably changed or was removed: keep retrying until it works.
        while (_running)
        {
            await Task.Delay(700);
            lock (_gate)
            {
                if (!_running) return;
                StopInternal();
                try { StartInternal(); return; }
                catch { StopInternal(); }
            }
        }
    }
}
