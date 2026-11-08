#!/usr/bin/env bash
# Targeting/selection experiments for the Stryker.NET spike. Run from this directory.
cd "$(dirname "$0")/fixture" || exit 1
export MSBUILDDISABLENODEREUSE=1
PY=../../../../../../../.venv/Scripts/python
CT=tests/Core.Tests/Core.Tests.csproj; IT=tests/Integration.Tests/Integration.Tests.csproj
run() { name=$1; shift; echo "=== $name: $*"; dotnet stryker "$@" -r json -r progress -O ../out/$name > ../out/$name.log 2>&1; echo "exit $?"; grep -aE "WRN|ERR|tests found|mutants created" ../out/$name.log | cut -c1-200; f=$(ls ../out/$name/reports/mutation-report.json 2>/dev/null) && $PY ../summarize.py $f; }
run mutate1 -s Fixture.sln -p Core.csproj -tp $CT -tp $IT -m "**/Calculator.cs"
run mutateExcl -s Fixture.sln -p Core.csproj -tp $CT -m "**/*.cs" -m "!**/Calculator.cs"
printf '{"stryker-config":{"test-case-filter":"FullyQualifiedName~Core.Tests.CalculatorTests"}}' > ../out/filter-config.json
run filterVstest -s Fixture.sln -p Core.csproj -tp $CT -f ../out/filter-config.json
run filterMtp -s Fixture.sln -p Core.csproj -tp tests/Core.V3Tests/Core.V3Tests.csproj -f ../out/filter-config.json
run tfm10 -s Fixture.sln -p Multi.csproj -tp $CT --target-framework net10.0
run tfmMissing -s Fixture.sln -p Multi.csproj -tp $CT --target-framework net6.0
run slnx -s Fixture.slnx -p Core.csproj -tp $CT
