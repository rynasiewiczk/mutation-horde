import { isAbsolute, relative, resolve } from 'node:path';

/** A file as the workspace-relative `/` key the protocol wants, rebasing an absolute (Windows or POSIX) path. */
export function toWorkspacePath(workspace, file) {
  const slashed = file.replace(/\\/g, '/');
  const root = workspace.replace(/\\/g, '/').replace(/\/+$/, '');
  if (!isAbsolute(file) && !/^[A-Za-z]:\//.test(slashed)) return slashed.replace(/^\.\//, '');
  const lower = (s) => (/^[A-Za-z]:\//.test(root) ? s.toLowerCase() : s);
  if (lower(slashed).startsWith(`${lower(root)}/`)) return slashed.slice(root.length + 1);
  return relative(resolve(workspace), resolve(file)).replace(/\\/g, '/');
}
