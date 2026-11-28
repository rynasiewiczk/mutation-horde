package pl.rynasiewicz.mutationtesting.pit;

/** What ignored a mutant: a rule of `mutation-ignore.json` or an inline marker in a source file. */
interface Ignore {
  /** `mutation-ignore.json#<index>` or `<path>:<line>`, shown wherever the ignore is reported. */
  String source();

  /** The reason as reported on an ignored mutant: `<reason> (ignored by <source>)`. */
  String statusReason();
}
