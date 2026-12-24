function Get-ComparisonProtocol {
    param(
        [Parameter(Mandatory)] [ValidateSet('Reference','Control','Drain')] [string]$Study,
        [switch]$Smoke
    )
    # The runner and validator use this fixed protocol, never a manifest-defined matrix.
    $order = @('baseline','candidate','LBQ','LBQ','candidate','baseline')
    $cells = @()
    if ($Study -eq 'Control') {
        $order = @('baselineA','candidate','baselineB','LBQ','LBQ','baselineB','candidate','baselineA')
        $cells = @([ordered]@{name='Transfer-8-1';filter='QueueTransferBenchmark.producers8$';parameters=@('-p','workers=1')})
    } elseif ($Study -eq 'Drain') {
        foreach ($collision in @('false','true')) {
            $cells += [ordered]@{name="drain-$collision";filter='QueueCollisionDrainBenchmark.drain$';parameters=@('-p',"collision=$collision")}
        }
    } else {
        foreach ($suite in @('Pool','Transfer')) {
            foreach ($producers in @(1,8,32)) {
                foreach ($workers in @(1,8)) {
                    $cells += [ordered]@{name="$suite-$producers-$workers";filter="Queue${suite}Benchmark.producers${producers}$";
                        parameters=@('-p',"workers=$workers",'-p','tokens=0')}
                }
            }
        }
    }
    if ($Smoke) { $cells = @($cells[0]) }
    [pscustomobject]@{
        kind = if ($Smoke) {'smoke-not-performance-evidence'} elseif ($Study -eq 'Reference') {'interleaved-reference-measurement'} else {'diagnostic-not-acceptance-evidence'}
        order = $order
        cells = $cells
        warmupIterations = if ($Smoke) {0} elseif ($Study -eq 'Control') {5} else {3}
        measurementIterations = if ($Smoke) {1} else {5}
        measurementTime = if ($Smoke) {'100ms'} elseif ($Study -eq 'Control') {'2s'} else {'1s'}
        jmhMeasurementTime = if ($Smoke) {'100 ms'} elseif ($Study -eq 'Control') {'2 s'} else {'1 s'}
    }
}
