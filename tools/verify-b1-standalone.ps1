[CmdletBinding()]
param(
    [string] $Jdk = 'C:\Users\krzgo\AppData\Local\javm\jdk\temurin@25.0.4',
    [string] $PhpImage = 'php@sha256:dbf32b33595283b79fd1a37ebc1614bdf1b83d3750daad9a57d67dbb9b96ec16',
    # The same PHP 8.5.13 with ext/mysqli (no reference image has it): Dockerfile in target/w3-3b/agents/mysqli.
    [string] $MysqliImage = 'w3-3b-php-mysqli:8.5',
    # The reference containers run on these CPUs (docker --cpuset-cpus).
    [string] $Cpus = '0-13'
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$src = Join-Path $root 'src/main/java/pl/codeloom/php'
$fixtures = Join-Path $root 'src/test/resources/b1'
$work = Join-Path $root ('target/b1-standalone/' + [guid]::NewGuid().ToString('N'))
$classes = (New-Item -ItemType Directory -Force -Path (Join-Path $work 'classes')).FullName
$javac = Join-Path $Jdk 'bin/javac.exe'
$java = Join-Path $Jdk 'bin/java.exe'
# MySQL's wire protocol (core/MysqlDriver, core/PdoConnection) and SQLite (core/PdoConnection) load only when used.
$mariadb = Join-Path $env:USERPROFILE '.m2/repository/org/mariadb/jdbc/mariadb-java-client/3.5.1/mariadb-java-client-3.5.1.jar'
$sqlite = Join-Path $env:USERPROFILE '.m2/repository/org/xerial/sqlite-jdbc/3.53.4.0/sqlite-jdbc-3.53.4.0.jar'
$classPath = "$classes;$mariadb;$sqlite"

# Use OS byte streams. Windows PowerShell's native-output redirection decodes, then re-encodes text.
function Capture([string] $exe, [string] $arguments, [string] $file, [string] $diagnostics, [int] $expectedExit = 0) {
    $start = New-Object System.Diagnostics.ProcessStartInfo
    $start.FileName = $exe
    $start.Arguments = $arguments
    $start.WorkingDirectory = $work
    $start.UseShellExecute = $false
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = [bool]$diagnostics
    $p = [System.Diagnostics.Process]::Start($start)
    try {
        if ($diagnostics) { $readErrors = $p.StandardError.ReadToEndAsync() }
        $out = [System.IO.File]::Create($file)
        try { $p.StandardOutput.BaseStream.CopyTo($out) } finally { $out.Dispose() }
        $p.WaitForExit()
        if ($diagnostics) { [IO.File]::WriteAllText($diagnostics,$readErrors.Result) }
        if ($p.ExitCode -ne $expectedExit) { throw "$exe exited with $($p.ExitCode)" }
    } finally { $p.Dispose() }
}

$version = & $javac -version
if ($LASTEXITCODE -ne 0 -or $version -notmatch '^javac 25\.0\.4$') { throw "Unexpected compiler: $version" }
$phpVersion = & docker run --rm --cpuset-cpus $Cpus $PhpImage php -v
if ($LASTEXITCODE -ne 0 -or $phpVersion[0] -notmatch '^PHP 8\.5\.13 ') { throw "Unexpected PHP image: $phpVersion" }
Write-Host "$version / $($phpVersion[0])"
# The shared builtin core (pl.codeloom.php.core) and its FFM infrastructure are Truffle-free too; only the
# native-image Feature (ffi/NativeCallsFeature) needs the GraalVM SDK.
$sources = @(
    foreach ($dir in 'parser/zend','ir','b1','core','ffi') {
        Get-ChildItem (Join-Path $src $dir) -Recurse -Filter '*.java' | Where-Object Name -ne 'NativeCallsFeature.java' |
            ForEach-Object FullName
    }
    foreach ($name in 'parser/Ast.java','parser/AstBody.java','parser/JumpChecks.java','parser/Names.java','runtime/Phases.java') {
        Join-Path $src $name
    }
)
$argfile = Join-Path $work 'sources.txt'
[IO.File]::WriteAllLines($argfile, [string[]]($sources | ForEach-Object { '"' + $_.Replace('\','/') + '"' }),
    (New-Object Text.UTF8Encoding($false)))
& $javac --release 25 -encoding UTF-8 -proc:none --class-path $classPath --source-path $classes -d $classes "@$argfile"
if ($LASTEXITCODE -ne 0) { throw 'Truffle-free compilation failed' }
# The core's php-src tables (arity.txt, params.txt, ...) are resources next to its classes.
$resources = Join-Path $root 'src/main/resources/pl/codeloom/php/core'
$coreClasses = Join-Path $classes 'pl/codeloom/php/core'
Get-ChildItem $resources -File | Copy-Item -Destination $coreClasses
foreach ($dir in 'b1/runtime','core','ffi') {
    & $java -cp $classPath pl.codeloom.php.b1.B1Lint (Join-Path $classes "pl/codeloom/php/$dir")
    if ($LASTEXITCODE -ne 0) { throw "Lint of $dir failed" }
}
# The HTTP server's classes (B1HttpMain and its nested classes) sit beside the compiler in b1/: lint them by file.
$httpClasses = @(Get-ChildItem (Join-Path $classes 'pl/codeloom/php/b1') -File -Filter 'B1HttpMain*.class' | ForEach-Object { $_.FullName })
if ($httpClasses.Count -eq 0) { throw 'No B1HttpMain classes to lint' }
& $java -cp $classPath pl.codeloom.php.b1.B1Lint @httpClasses
if ($LASTEXITCODE -ne 0) { throw 'Lint of B1HttpMain failed' }

$cases = @('contract_d17','w1d35_aget','w1d35_hooks','w1d35_post','w1d35_eval_mega','w1d35_sideblob','w1d35_outline','w2_bound_closure','w2_gc','w2b_generators','w2b_fibers','d17_fixture','large-function')
# W3-3's shared builtins run at B1's language level (B1Main -Db1.extended=true, as B1BatchMain --extended).
$extended = @('w3_3_pcre','w3_3_json','w3_3_strings','w3_3_fixes')
# W3-3b's extension fixtures (serialize, date, files, cURL, ...) are found by name.
$extended += @(Get-ChildItem $fixtures -Filter 'w3_3b_*.php' | Sort-Object Name | ForEach-Object BaseName)
# mysqli without a server (the live fixtures need gate2-mariadb), against the PHP image with ext/mysqli.
$extended += @('mysqli/offline')
# W3-4a's OOP fixtures (classes, magic, ArrayAccess/Iterator/Countable, autoloading; w3_4a_fatal_* end in a fatal).
$extended += @(Get-ChildItem $fixtures -Filter 'w3_4a_*.php' | Sort-Object Name | ForEach-Object BaseName)
# W3-4b's lifecycle fixtures (namespaces, superglobals, include, error handlers, exit; w3_4b_fatal_* end in a fatal,
# w3_4b_exit_code exits with 3).
$extended += @(Get-ChildItem $fixtures -Filter 'w3_4b_*.php' | Sort-Object Name | ForEach-Object BaseName)
# W4-1's attribute fixtures (w4_1_fatal_* end in a compile or link fatal, or an uncaught exception's).
$extended += @(Get-ChildItem $fixtures -Filter 'w4_1_*.php' | Sort-Object Name | ForEach-Object BaseName)
# Krok B's WordPress gaps (user constants beside the engine's, ob_start flags, RegexIterator).
$extended += @(Get-ChildItem $fixtures -Filter 'w5_krokb_*.php' | Sort-Object Name | ForEach-Object BaseName)
# W5-5.1's lazy linking: one function before and after its first call (statics, callables, Reflection, argument
# hand-over), fiber bodies linked by a function's first call inside a fiber.
$extended += @(Get-ChildItem $fixtures -Filter 'w5_lazy_*.php' | Sort-Object Name | ForEach-Object BaseName)
$cases += $extended
$cases += @(Get-ChildItem $fixtures -Filter 'w2_audit_*.php' | Sort-Object Name | ForEach-Object BaseName)
$cases += @(Get-ChildItem (Join-Path $fixtures 'audit_d35') -Filter '*.php' | Sort-Object Name | ForEach-Object { 'audit_d35/' + $_.BaseName })
# These D17 contracts target both backends; the other audit files exercise legacy Truffle translation.
$cases += @('ownership','nested','sends','return_cleanup','catch_binding','construction','trace','operations',
    'shutdown','binary_operands','drain_collections','shutdown_repeat','handler_shutdown','exception_signatures',
    'late_class','handler_top' | ForEach-Object { "audit/$_" })
foreach ($name in $cases) {
    $label = $name.Replace('/', '-')
    $actual = Join-Path $work "$label.b1.stdout"
    $oracle = Join-Path $work "$label.php.stdout"
    $relative = if ($name.StartsWith('audit/')) { $name.Substring(6) } else { $name }
    $dir = switch -Wildcard ($name) {
        'audit/*' { Join-Path $fixtures 'audit' }
        'd17_fixture'    { Join-Path $root 'bench/b1-precheck/probe-b/php-ref' }
        'large-function' { Join-Path $root 'src/test/resources/compile' }
        'mysqli/*'       { Join-Path $fixtures 'mysqli' }
        default          { $fixtures }
    }
    if ($name.StartsWith('mysqli/')) { $relative = $name.Substring(7) }
    $image = if ($name.StartsWith('mysqli/')) { $MysqliImage } else { $PhpImage }
    $script = Join-Path $dir "$relative.php"
    $expectedExit = if ($name -eq 'w3_4b_r2_fatal_exit') { 90 }
        elseif ($name -eq 'w2_audit_callable_fatal' -or $name -like 'audit_d35/fatal_*' -or $name -like 'w3_4a_fatal_*' -or $name -like 'w3_4b_fatal_*' -or $name -like 'w3_4b_r1_fatal_*' -or $name -like 'w3_4b_r2_fatal_*' -or $name -like 'w4_1_fatal_*') { 255 }
        elseif ($name -eq 'w3_4b_exit_code') { 3 }
        elseif ($name -eq 'w3_4b_r3_exit_string') { 3 }
        elseif ($name -eq 'w3_4b_r1_exit_destructor') { 16 }
        elseif ($name -eq 'w3_4b_r1_exit_buffer') { 32 }
        elseif ($name -eq 'w3_4b_r1_exit_nested_buffer') { 28 }
        elseif ($name -eq 'w3_4b_r1_exit_shutdown_buffer') { 29 }
        elseif ($name -eq 'w3_4b_r1_exit_generator') { 23 }
        elseif ($name -eq 'w3_4b_r1_exit_static') { 24 }
        elseif ($name -eq 'w3_4b_r1_exit_cycle') { 25 }
        elseif ($name -eq 'w3_4b_r1_exit_handler') { 26 }
        elseif ($name -eq 'w3_4b_r1_exit_stops_phase') { 27 } else { 0 }
    Capture 'docker' "run --rm --cpuset-cpus $Cpus -v ""${dir}:/fixtures:ro"" $image php /fixtures/$relative.php" $oracle $null $expectedExit
    $expected = [Convert]::ToBase64String([IO.File]::ReadAllBytes($oracle))
    if ($name -eq 'd17_fixture' -and (Get-Item $oracle).Length -ne 556) { throw 'Unexpected D17 transcript length' }
    $budgets = if ($name -in 'w1d35_outline','w2b_generators') { 7500,220 } else { 7500 }
    foreach ($budget in $budgets) {
        $log = "$label-$budget.log"
        $report = Join-Path $work "$label-$budget.lint"
        $level = if ($name -in $extended) { '-Db1.extended=true ' } else { '' }
        Capture $java "--enable-native-access=ALL-UNNAMED $level-XX:+UnlockExperimentalVMOptions -XX:-UseJVMCICompiler -Xlog:class+load=info:file=$log -cp ""$classPath"" pl.codeloom.php.b1.B1Main ""$script"" /fixtures/$relative.php $budget" $actual $report $expectedExit
        $log = Join-Path $work $log
        if (Select-String -Path $log -Pattern 'com[./]oracle[./]truffle[./]' -Quiet) { throw 'Truffle class loaded' }
        $hidden = @(Select-String -Path $log -Pattern ' pl\.codeloom\.php\.b1\.Compiled\d+/0x[0-9a-f]+ source: __JVM_LookupDefineClass__')
        foreach ($file in $actual, (Join-Path $fixtures "$name.stdout")) {
            if ([Convert]::ToBase64String([IO.File]::ReadAllBytes($file)) -cne $expected) { throw "$file differs from PHP" }
        }
        if ($expectedExit -eq 255) {
            if ($name -eq 'w2_audit_callable_fatal' -and $hidden.Count -ne 0) { throw 'Compile fatal after hidden classes were published' }
            Write-Host "$name verified fatal, exit 255, $($hidden.Count) hidden classes and 0 Truffle loads."
            continue
        }
        # MariaDB Connector/J (mysqli's wire protocol) notes on stderr that it has no SLF4J logger
        $stats = (@(Get-Content $report) | Where-Object { $_ -notmatch '^SLF4J: ' }) -join "`n"
        $stats = $stats.Trim()
        if ($stats -notmatch '^B1Lint: (\d+) hidden classes \((\d+) eval\), 0 violations; live destructibles: 0; outline helpers: (\d+); max Code: (\d+)$') {
            throw "Invalid execution report for $name. $stats"
        }
        if ($hidden.Count -eq 0 -or $hidden.Count -ne [int]$Matches[1]) { throw "Hidden class count differs from lint count for $name" }
        if ($name -eq 'w1d35_eval_mega' -and [int]$Matches[2] -eq 0) { throw 'Missing runtime eval compilations' }
        if ($budget -eq 220 -and [int]$Matches[3] -lt 2) { throw 'Expected forced outline helpers' }
        if ($name -eq 'large-function' -and [int]$Matches[3] -eq 0) { throw 'Automatic outlining did not trigger' }
        if ([int]$Matches[4] -gt $budget) { throw 'Method exceeds budget' }
        Write-Host $stats
        Write-Host "$name ($budget B): $($hidden.Count) hidden classes, 0 Truffle loads, $((Get-Item $oracle).Length) bytes match PHP."
    }
}
# Gate 1: the seven WordPress kernels (bench/gate1/run.php all 2 dump) at B1's language level print PHP's bytes,
# each result's rendering included; only the per-iteration nanoseconds column differs.
$gate = Join-Path $root 'bench/gate1'
if (!(Test-Path (Join-Path $gate 'corpus.php')) -or !(Test-Path (Join-Path $gate 'wordpress/wp-includes/plugin.php'))) {
    throw "Gate 1's WordPress files and corpus are not fetched (bench/gate1/fetch.sh)"
}
$gateOracle = Join-Path $work 'gate1.php.stdout'
$gateActual = Join-Path $work 'gate1.b1.stdout'
$gateReport = Join-Path $work 'gate1.lint'
Capture 'docker' "run --rm --cpuset-cpus $Cpus -v ""${gate}:/g:ro"" -w /g $PhpImage php run.php all 2 dump" $gateOracle $null
$driver = Join-Path $gate 'run.php'
Capture $java "--enable-native-access=ALL-UNNAMED -Db1.extended=true -XX:+UnlockExperimentalVMOptions -XX:-UseJVMCICompiler -Xlog:class+load=info:file=gate1.log -cp ""$classPath"" pl.codeloom.php.b1.B1Main ""$driver"" ""$driver"" 7500 1 all 2 dump" $gateActual $gateReport
if (Select-String -Path (Join-Path $work 'gate1.log') -Pattern 'com[./]oracle[./]truffle[./]' -Quiet) { throw 'Truffle class loaded by Gate 1' }
function Get-Gate1Text([string] $file) {
    # "kernel iteration nanoseconds checksum": the nanoseconds become T; the bytes are read as ISO-8859-1
    $lines = [IO.File]::ReadAllText($file, [Text.Encoding]::GetEncoding(28591)).Split("`n")
    for ($i = 0; $i -lt $lines.Length; $i++) {
        $fields = $lines[$i].Split(' ')
        if ($fields.Length -eq 4 -and $fields[2] -match '^\d+$' -and $fields[3].Contains(':')) { $fields[2] = 'T'; $lines[$i] = $fields -join ' ' }
    }
    return $lines -join "`n"
}
$gateExpected = Get-Gate1Text $gateOracle
if ((Get-Gate1Text $gateActual) -cne $gateExpected) { throw 'Gate 1 output differs from PHP' }
$kernelLines = @(([regex]::Matches($gateExpected, '(?m)^(hooks|escape|slugs|wpautop|wptexturize|blocks|kses) [12] T \d+:[0-9a-f]+$'))).Count
if ($kernelLines -ne 14) { throw "Expected 14 Gate 1 kernel lines, found $kernelLines" }
$stats = (Get-Content $gateReport -Raw).Trim()
if ($stats -notmatch '^B1Lint: (\d+) hidden classes \((\d+) eval\), 0 violations; live destructibles: 0; outline helpers: (\d+); max Code: (\d+)$') {
    throw "Invalid execution report for Gate 1. $stats"
}
$hidden = @(Select-String -Path (Join-Path $work 'gate1.log') -Pattern ' pl\.codeloom\.php\.b1\.Compiled\d+/0x[0-9a-f]+ source: __JVM_LookupDefineClass__')
if ($hidden.Count -ne [int]$Matches[1]) { throw 'Hidden class count differs from lint count for Gate 1' }
if ([int]$Matches[4] -gt 7500) { throw 'Method exceeds budget' }
Write-Host $stats
Write-Host "Gate 1: 7 kernels x 2 iterations, $((Get-Item $gateOracle).Length) bytes match PHP (timing column aside), 0 Truffle loads."

# Check request reinitialization with a statement-bound class and a static initializer.
$repeat = Join-Path $fixtures 'w2_audit_repeat.php'
$repeatOut = Join-Path $work 'repeat.stdout'
Capture $java "--enable-native-access=ALL-UNNAMED -cp ""$classPath"" pl.codeloom.php.b1.B1Main ""$repeat"" /fixtures/w2_audit_repeat.php 7500 3" $repeatOut (Join-Path $work 'repeat.methods')
if ([IO.File]::ReadAllText($repeatOut) -cne ([IO.File]::ReadAllText((Join-Path $work 'w2_audit_repeat.php.stdout')) * 3)) { throw 'Repeated request output differs from PHP' }

# Each request calls Query::sql 600 times. Keep compilation events separate from the PHP bytes.
$script = Join-Path $root 'src/test/resources/compile/large-function.php'
$compilation = Join-Path $work 'large-function.c2.log'
$methods = Join-Path $work 'large-function.methods'
$warmOutput = Join-Path $work 'large-function.c2.stdout'
Capture $java "--enable-native-access=ALL-UNNAMED -Xbatch -Xmx256m -XX:+UnlockExperimentalVMOptions -XX:-UseJVMCICompiler -XX:CompileThresholdScaling=0.12 -Xlog:jit+compilation=debug:file=large-function.c2.log:uptimemillis -Xlog:class+load=info:file=c2-loads.log -cp ""$classPath"" pl.codeloom.php.b1.B1Main ""$script"" /fixtures/large-function.php 7500 12" $warmOutput $methods
$expectedWarm = [Text.Encoding]::ASCII.GetBytes(("1094741`n" * 12))
if ([Convert]::ToBase64String([IO.File]::ReadAllBytes($warmOutput)) -cne [Convert]::ToBase64String($expectedWarm)) { throw 'C2 output differs from PHP' }
$steadyMarker = Select-String -Path $methods -Pattern '^STEADY (\d+)$'
if (@($steadyMarker).Count -ne 1) { throw 'Missing steady-state timestamp' }
$steady = [long]$steadyMarker.Matches[0].Groups[1].Value
if (Select-String -Path (Join-Path $work 'c2-loads.log') -Pattern 'com[./]oracle[./]truffle[./]' -Quiet) { throw 'Truffle loaded during warmup' }
$hot = @(Select-String -Path $methods -Pattern '^METHOD Query::sql (\S+) (run|fragment\S*) (\d+)$')
$names = @($hot | ForEach-Object { $_.Matches[0].Groups[2].Value } | Sort-Object -Unique)
if ($names.Count -ne 9 -or $hot.Count -ne 9 -or $names -notcontains 'run') { throw 'Missing Query::sql method sizes' }
foreach ($line in (Get-Content $methods)) { Write-Host $line }
foreach ($entry in $hot) {
    $groups = $entry.Matches[0].Groups
    $symbol = [regex]::Escape($groups[1].Value + '::' + $groups[2].Value)
    $size = $groups[3].Value
    $events = Select-String -Path $compilation -Pattern "^\[(\d+)ms\]\s+(\d+)\s+[!bs ]*4\s+$symbol \($size bytes\)\s*(.*)$"
    $live = @{}
    foreach ($event in $events) {
        $fields = $event.Matches[0].Groups
        $id = $fields[2].Value
        $time = [long]$fields[1].Value
        $status = $fields[3].Value.Trim()
        if (!$status) { $live[$id] = $time }
        elseif ($status -match 'not entrant|zombie') {
            if ($time -ge $steady) { throw "$symbol lost Tier 4 during steady state: $event" }
            $live.Remove($id)
        }
    }
    if (@($live.Values | Where-Object { $_ -lt $steady }).Count -eq 0) {
        throw "Missing live regular Tier 4 installation before steady state for $symbol"
    }
}
Write-Host "C2 Tier 4 installed Query::sql run and all $($hot.Count - 1) fragment methods."
Write-Host "Evidence in $work."
