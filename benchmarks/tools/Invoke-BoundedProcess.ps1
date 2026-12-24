function Invoke-BoundedProcess {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory)] [string]$FilePath,
        [string[]]$ArgumentList = @(),
        [Parameter(Mandatory)] [string]$StandardOutputPath,
        [Parameter(Mandatory)] [string]$StandardErrorPath,
        [Parameter(Mandatory)] [System.Diagnostics.Stopwatch]$BudgetClock,
        [Parameter(Mandatory)] [ValidateRange(1, 2147483647)] [int]$TimeoutSeconds
    )

    $ErrorActionPreference = 'Stop'
    if (!$BudgetClock.IsRunning) { throw 'BudgetClock must already be running.' }
    $invocationClock = [System.Diagnostics.Stopwatch]::StartNew()
    $deadlineMilliseconds = [long]$TimeoutSeconds * 1000
    $result = [ordered]@{
        ProcessId = $null
        ExitCode = $null
        TimedOut = $false
        StopReason = 'not-started'
        CleanupSucceeded = $true
        ProcessTreeTerminationRequested = $false
        OutputComplete = $false
        ElapsedMilliseconds = 0L
        BudgetElapsedMilliseconds = 0L
        Error = $null
        CleanupError = $null
        StreamError = $null
    }
    $process = $null
    $started = $false
    $stdoutFile = $null
    $stderrFile = $null
    $copyTasks = @()
    $copyCancellation = [System.Threading.CancellationTokenSource]::new()

    try {
        if ($BudgetClock.ElapsedMilliseconds -ge $deadlineMilliseconds) {
            $result.TimedOut = $true
            $result.StopReason = 'budget-exhausted-before-start'
        } else {
            # CreateNew also protects against an output-path race after validation.
            # Opening both files before starting prevents a child from running when
            # either output cannot be recorded. Existing files are never replaced.
            $stdoutFile = [System.IO.FileStream]::new($StandardOutputPath,
                [System.IO.FileMode]::CreateNew, [System.IO.FileAccess]::Write,
                [System.IO.FileShare]::Read, 81920, $true)
            $stderrFile = [System.IO.FileStream]::new($StandardErrorPath,
                [System.IO.FileMode]::CreateNew, [System.IO.FileAccess]::Write,
                [System.IO.FileShare]::Read, 81920, $true)
            $process = [System.Diagnostics.Process]::new()
            $process.StartInfo = [System.Diagnostics.ProcessStartInfo]::new()
            $process.StartInfo.FileName = $FilePath
            $process.StartInfo.UseShellExecute = $false
            $process.StartInfo.CreateNoWindow = $true
            $process.StartInfo.RedirectStandardOutput = $true
            $process.StartInfo.RedirectStandardError = $true
            foreach ($argument in $ArgumentList) {
                $process.StartInfo.ArgumentList.Add($argument)
            }

            if ($BudgetClock.ElapsedMilliseconds -ge $deadlineMilliseconds) {
                $result.TimedOut = $true
                $result.StopReason = 'budget-exhausted-before-start'
            } else {
                if (!$process.Start()) { throw 'Process.Start did not start a process.' }
                $started = $true
                $result.ProcessId = $process.Id
                $copyTasks += $process.StandardOutput.BaseStream.CopyToAsync($stdoutFile, 81920, $copyCancellation.Token)
                $copyTasks += $process.StandardError.BaseStream.CopyToAsync($stderrFile, 81920, $copyCancellation.Token)

                while ($true) {
                    foreach ($task in $copyTasks) {
                        if ($task.IsFaulted) { throw $task.Exception.GetBaseException() }
                        if ($task.IsCanceled) { throw 'Output copying was canceled unexpectedly.' }
                    }
                    $exited = $process.HasExited
                    $copied = $copyTasks[0].IsCompleted -and $copyTasks[1].IsCompleted
                    # A late observation is conservatively a timeout, even if the
                    # process finished while this thread was not scheduled.
                    $remaining = $deadlineMilliseconds - $BudgetClock.ElapsedMilliseconds
                    if ($remaining -le 0) {
                        $result.TimedOut = $true
                        $result.StopReason = if ($exited) { 'output-timeout' } else { 'process-timeout' }
                        break
                    }
                    if ($exited -and $copied) {
                        $result.ExitCode = $process.ExitCode
                        $result.StopReason = 'exited'
                        $result.OutputComplete = $true
                        break
                    }
                    $waitMilliseconds = [int][Math]::Min(100, $remaining)
                    if ($exited) {
                        # A descendant can keep a redirected pipe open after its
                        # parent exits; output completion shares the same deadline.
                        [System.Threading.Thread]::Sleep($waitMilliseconds)
                    } else {
                        [void]$process.WaitForExit($waitMilliseconds)
                    }
                }
            }
        }
    } catch {
        $result.Error = $_.Exception.Message
        $result.StopReason = if ($started) { 'process-or-output-error' } else { 'process-start-error' }
    } finally {
        # The grace period is one shared five-second budget, not five seconds per
        # process/stream. It is cleanup overhead, recorded in elapsed time, and is
        # never available to a subsequent benchmark invocation.
        $cleanupClock = [System.Diagnostics.Stopwatch]::StartNew()
        if ($started) {
            try {
                if (!$process.HasExited) {
                    # Only this invocation's process and its descendants are owned.
                    # No process-name or system-wide stop operation is used.
                    $result.ProcessTreeTerminationRequested = $true
                    $process.Kill($true)
                }
                while (!$process.HasExited -and $cleanupClock.ElapsedMilliseconds -lt 5000) {
                    $remainingCleanup = 5000 - $cleanupClock.ElapsedMilliseconds
                    [void]$process.WaitForExit([int][Math]::Max(0, [Math]::Min(100, $remainingCleanup)))
                }
                if ($process.HasExited) {
                    $result.ExitCode = $process.ExitCode
                } else {
                    $result.CleanupSucceeded = $false
                    $result.CleanupError = 'Owned process did not exit within the cleanup budget.'
                }
            } catch {
                $result.CleanupSucceeded = $false
                $result.CleanupError = $_.Exception.Message
            }
        }

        if ($copyTasks.Count -eq 2) {
            while ((!$copyTasks[0].IsCompleted -or !$copyTasks[1].IsCompleted) -and
                    $cleanupClock.ElapsedMilliseconds -lt 5000) {
                $remainingCleanup = 5000 - $cleanupClock.ElapsedMilliseconds
                [System.Threading.Thread]::Sleep([int][Math]::Max(0, [Math]::Min(20, $remainingCleanup)))
            }
            $result.OutputComplete = $copyTasks[0].Status -eq [System.Threading.Tasks.TaskStatus]::RanToCompletion -and
                $copyTasks[1].Status -eq [System.Threading.Tasks.TaskStatus]::RanToCompletion
            if (!$result.OutputComplete) {
                $streamErrors = @($copyTasks | ForEach-Object {
                    if ($_.IsFaulted) { $_.Exception.GetBaseException().Message }
                    elseif ($_.IsCanceled) { 'Output copy was canceled.' }
                    elseif (!$_.IsCompleted) { 'Output pipe did not close within the cleanup budget.' }
                })
                $result.StreamError = $streamErrors -join '; '
                $result.CleanupSucceeded = $false
            }
        }
        if (!$result.OutputComplete) { $copyCancellation.Cancel() }
        # Closing the pipe releases a pending read without an unbounded task wait.
        if ($started) {
            foreach ($reader in @($process.StandardOutput, $process.StandardError)) {
                try { $reader.Dispose() } catch {
                    $result.CleanupSucceeded = $false
                    $result.CleanupError = (@($result.CleanupError, $_.Exception.Message) | Where-Object { $null -ne $_ }) -join '; '
                }
            }
        }
        $disposeTasks = @()
        foreach ($stream in @($stdoutFile, $stderrFile)) {
            if ($null -ne $stream) {
                try { $disposeTasks += $stream.DisposeAsync().AsTask() } catch {
                    $result.OutputComplete = $false
                    $result.CleanupSucceeded = $false
                    $result.StreamError = (@($result.StreamError, $_.Exception.Message) | Where-Object { $null -ne $_ }) -join '; '
                }
            }
        }
        while (@($disposeTasks | Where-Object { !$_.IsCompleted }).Count -gt 0 -and
                $cleanupClock.ElapsedMilliseconds -lt 5000) {
            $remainingCleanup = 5000 - $cleanupClock.ElapsedMilliseconds
            [System.Threading.Thread]::Sleep([int][Math]::Max(0, [Math]::Min(20, $remainingCleanup)))
        }
        foreach ($task in $disposeTasks) {
            if ($task.Status -ne [System.Threading.Tasks.TaskStatus]::RanToCompletion) {
                $result.OutputComplete = $false
                $result.CleanupSucceeded = $false
                $disposeError = if ($task.IsFaulted) { $task.Exception.GetBaseException().Message }
                    else { 'Output file did not close within the cleanup budget.' }
                $result.StreamError = (@($result.StreamError, $disposeError) | Where-Object { $null -ne $_ }) -join '; '
            }
        }
        $copyCancellation.Dispose()
        if ($null -ne $process) { $process.Dispose() }
        if ($result.StopReason -eq 'exited' -and (!$result.CleanupSucceeded -or !$result.OutputComplete)) {
            $result.StopReason = 'output-cleanup-error'
        }
        $result.ElapsedMilliseconds = $invocationClock.ElapsedMilliseconds
        $result.BudgetElapsedMilliseconds = $BudgetClock.ElapsedMilliseconds
    }
    [pscustomobject]$result
}
