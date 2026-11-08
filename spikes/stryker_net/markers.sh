#!/usr/bin/env bash
# Kill a Stryker run mid-way and report whether test bin/ Core.dll carries Stryker's mutant switch,
# before and after a plain `dotnet build`.
cd "$(dirname "$0")/fixture" || exit 1
export MSBUILDDISABLENODEREUSE=1
m() { for f in tests/*/bin/Debug/net8.0/Core.dll; do printf "  %s: %s\n" "$f" "$(LC_ALL=C tr -d '\000' < "$f" | LC_ALL=C grep -aoc 'ActiveMutantNotInitValue')"; done; }
dotnet build Fixture.sln -nodeReuse:false -v q >/dev/null; echo "clean build:"; m
cp tests/Core.Tests/bin/Debug/net8.0/Core.dll ../out/clean-Core.dll
log=../out/kill-markers.log
dotnet stryker -s Fixture.sln -p Core.csproj -r json -O ../out/kill-markers > $log 2>&1 &
for i in $(seq 1 600); do grep -q "total mutants will be tested" $log && break; sleep 0.2; done
pid=$(powershell -NoProfile -c "(Get-CimInstance Win32_Process | ?{ \$_.CommandLine -match 'Stryker.CLI.dll|dotnet-stryker' -and \$_.Name -eq 'dotnet.exe' } | select -First 1).ProcessId" | tr -d '\r')
taskkill //PID $pid //T //F >/dev/null 2>&1; sleep 3
cp tests/Core.Tests/bin/Debug/net8.0/Core.dll ../out/mutated-Core.dll
echo "after kill:"; m
dotnet build Fixture.sln -nodeReuse:false -v q >/dev/null; echo "after plain dotnet build:"; m
