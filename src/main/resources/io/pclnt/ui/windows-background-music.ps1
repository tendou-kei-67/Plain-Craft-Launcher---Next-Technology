$ErrorActionPreference = 'Stop'
$encoding = New-Object System.Text.UTF8Encoding($false)
[Console]::InputEncoding = $encoding
[Console]::OutputEncoding = $encoding
$null = [Windows.Media.Playback.MediaPlayer,Windows.Media,ContentType=WindowsRuntime]
$null = [Windows.Media.Core.MediaSource,Windows.Media,ContentType=WindowsRuntime]
$null = [Windows.Storage.StorageFile,Windows.Storage,ContentType=WindowsRuntime]
Add-Type -AssemblyName System.Runtime.WindowsRuntime
$asTask = [System.WindowsRuntimeSystemExtensions].GetMethods().Where({
    $_.Name -eq 'AsTask' -and $_.IsGenericMethod -and $_.GetParameters().Count -eq 1 -and
    $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'
})[0].MakeGenericMethod([Windows.Storage.StorageFile])

# Queue WinRT callbacks in managed code. A PowerShell script block cannot run on a WinRT callback thread.
Add-Type -TypeDefinition @'
using System;
using System.Linq.Expressions;
using System.Collections.Concurrent;
using System.Threading.Tasks;
public static class PclMusicEvents {
    public static readonly ConcurrentQueue<string> Queue = new ConcurrentQueue<string>();
    public static Task<string> ReadCommand() {
        return Task.Factory.StartNew(() => Console.ReadLine(), TaskCreationOptions.LongRunning);
    }
    public static void Attach(object source, string name, int generation, string property) {
        var evt = source.GetType().GetEvent(name);
        var signature = evt.EventHandlerType.GetMethod("Invoke").GetParameters();
        var sender = Expression.Parameter(signature[0].ParameterType);
        var args = Expression.Parameter(signature[1].ParameterType);
        var call = Expression.Call(typeof(PclMusicEvents).GetMethod("Accept"),
            Expression.Constant(name), Expression.Constant(generation), Expression.Constant(property),
            Expression.Convert(args, typeof(object)));
        var handler = Expression.Lambda(evt.EventHandlerType, call, sender, args).Compile();
        evt.GetAddMethod().Invoke(source, new object[] { handler });
    }
    public static void Accept(string name, int generation, string property, object args) {
        try {
            string value = String.IsNullOrEmpty(property) ? "" : Convert.ToString(args.GetType().GetProperty(property).GetValue(args, null));
            Queue.Enqueue(generation + " " + name + " " + value);
        } catch (Exception) { }
    }
}
'@

function Close-Player {
    if ($script:player) {
        try { $script:player.SystemMediaTransportControls.IsEnabled = $false } catch {}
        try { $script:player.Source = $null } catch {}
        try { $script:player.Dispose() } catch {}
        $script:player = $null
    }
}

$player = $null
$id = 0
$last = ''
$system = $true
try {
    [Console]::WriteLine('ready')
    $inputLine = [PclMusicEvents]::ReadCommand()
    while ($true) {
        if ($inputLine.Wait(100)) {
            if ($null -eq $inputLine.Result) { break }
            $message = $inputLine.Result | ConvertFrom-Json
            if ($message.op -eq 'quit') { break }
            try {
                switch ($message.op) {
                    'load' {
                        Close-Player
                        $id = [int]$message.id
                        $last = ''
                        $uri = [uri]$message.uri
                        if (!$uri.IsFile -or $uri.IsUnc) { throw 'Invalid local media URI' }
                        $player = [Windows.Media.Playback.MediaPlayer]::new()
                        $player.CommandManager.IsEnabled = $false
                        $player.AutoPlay = $false
                        $player.Volume = [double]$message.volume
                        $system = [bool]$message.system
                        $control = $player.SystemMediaTransportControls
                        $control.IsEnabled = $system
                        $control.IsPlayEnabled = $true
                        $control.IsPauseEnabled = $true
                        $control.IsNextEnabled = $true
                        $control.IsStopEnabled = $false
                        [PclMusicEvents]::Attach($control, 'ButtonPressed', $id, 'Button')
                        [PclMusicEvents]::Attach($player, 'MediaEnded', $id, '')
                        [PclMusicEvents]::Attach($player, 'MediaFailed', $id, 'ErrorMessage')
                        [PclMusicEvents]::Attach($player, 'MediaOpened', $id, '')
                        $display = $control.DisplayUpdater
                        $display.Type = 'Music'
                        $display.MusicProperties.Title = [string]$message.title
                        $display.MusicProperties.Artist = 'PCL-NT'
                        $null = $display.Update()
                        $openFile = [Windows.Storage.StorageFile]::GetFileFromPathAsync($uri.LocalPath)
                        $fileTask = $asTask.Invoke($null, @($openFile))
                        $file = $fileTask.GetAwaiter().GetResult()
                        $player.Source = [Windows.Media.Core.MediaSource]::CreateFromStorageFile($file)
                        if ($message.play) { $player.Play() }
                    }
                    'play' { if ($player) { $player.Play() } }
                    'pause' { if ($player) { $player.Pause() } }
                    'stop' { Close-Player }
                    'volume' { if ($player) { $player.Volume = [double]$message.value } }
                    'system' {
                        $system = [bool]$message.value
                        if ($player) {
                            $control = $player.SystemMediaTransportControls
                            $control.IsEnabled = $system
                            $last = ''
                            [Console]::WriteLine("event $id SystemControls " + $control.IsEnabled)
                        }
                    }
                }
            } catch {
                [Console]::WriteLine("event $id MediaFailed " + ($_.Exception.Message -replace '[\r\n]+', ' '))
            }
            $inputLine = [PclMusicEvents]::ReadCommand()
        }
        $event = ''
        while ([PclMusicEvents]::Queue.TryDequeue([ref]$event)) { [Console]::WriteLine("event " + $event) }
        if ($player) {
            try {
                $session = $player.PlaybackSession
                $state = $session.PlaybackState.ToString()
                $ms = [long]$session.Position.TotalMilliseconds
                $length = [long]$session.NaturalDuration.TotalMilliseconds
                $snapshot = "state $id $state $ms $length"
                if ($last -ne $snapshot) {
                    if ($system) {
                        $player.SystemMediaTransportControls.PlaybackStatus = switch ($state) {
                            'Playing' { 'Playing' }
                            'Paused' { 'Paused' }
                            'Opening' { 'Changing' }
                            'Buffering' { 'Changing' }
                            default { 'Stopped' }
                        }
                    }
                    [Console]::WriteLine($snapshot)
                    $last = $snapshot
                }
            } catch {}
        }
    }
} finally {
    Close-Player
}
