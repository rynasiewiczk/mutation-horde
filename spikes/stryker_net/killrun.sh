#!/usr/bin/env bash
# Kill Stryker mid-run and inspect the test projects' bin/ output.
# Usage: killrun.sh <label> <reuse:0|1> [extra stryker args...]
cd "$(dirname "$0")/fixture" || exit 1
label=$1; reuse=$2; shift 2
if [ "$reuse" = 0 ]; then export MSBUILDDISABLENODEREUSE=1; else unset MSBUILDDISABLENODEREUSE; fi
procs() { powershell -NoProfile -c "Get-Process dotnet,testhost,vstest.console,MSBuild -EA SilentlyContinue | %{ \$_.Name + ' ' + \$_.Id }" | tr -d '' | sort; }
hashes() { md5sum tests/*/bin/*/net8.0/Core.dll 2>/dev/null | sed 's/ .*tests\// /'; }
powershell -NoProfile -c "Get-Process testhost,vstest.console -EA SilentlyContinue | Stop-Process -Force" >/dev/null
dotnet build-server shutdown >/dev/null 2>&1
dotnet build Fixture.sln -nodeReuse:false -v q > /dev/null && echo "baseline hashes:" && hashes
before=$(procs)
log=../out/kill-$label.log
dotnet stryker -s Fixture.sln -p Core.csproj -r json "$@" -O ../out/kill-$label > $log 2>&1 &
for i in $(seq 1 600); do grep -q "total mutants will be tested" $log && break; sleep 0.2; done
sleep 1
pid=$(powershell -NoProfile -c "(Get-CimInstance Win32_Process | ?{ \$_.CommandLine -match 'Stryker.CLI.dll|dotnet-stryker' -and \$_.Name -eq 'dotnet.exe' } | select -First 1).ProcessId" | tr -d '\r')
echo "killing stryker pid $pid (tree)"; taskkill //PID $pid //T //F >/dev/null 2>&1
sleep 3
echo "processes new after kill:"; comm -13 <(echo "$before") <(procs)
echo "hashes after kill:"; hashes
echo "dotnet test --no-build:"; dotnet test Fixture.sln --no-build 2>&1 | grep -aE "Passed!|Failed!|łącznie|error" | sed 's/,  *czas.*//'
echo "dotnet test (incremental build):"; dotnet test Fixture.sln -nodeReuse:false 2>&1 | grep -aE "Passed!|Failed!|łącznie|error" | sed 's/,  *czas.*//'
echo "hashes after incremental dotnet test:"; hashes
