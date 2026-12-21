namespace StrykerNetAdapter;

/// <summary>
/// What the adapter claims, only on the spike's evidence: per-file `--mutate` is exact (`fileTarget`);
/// mutant ids are assigned per run (no `stableIds`); the timeout is baseline-relative (no
/// `mutantTimeout`); no usable live source exists (no `liveEvents`). Test selection rides on
/// `test-case-filter`, which MTP runners ignore, so it is claimed only when every selected test
/// project runs on VSTest.
/// </summary>
public static class Capabilities
{
    /// <summary>Sources stay untouched; the build output is restored by `cleanup`.</summary>
    public static readonly bool MutatesInPlace = false;

    public static IReadOnlyList<string> Claimed(bool selectedTestProjectsAreAllVsTest) =>
        selectedTestProjectsAreAllVsTest ? ["fileTarget", "testSelection"] : ["fileTarget"];
}
