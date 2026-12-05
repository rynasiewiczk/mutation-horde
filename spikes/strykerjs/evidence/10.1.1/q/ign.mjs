class CallIgnorer {
  shouldIgnore(path) {
    if (path.isCallExpression && path.isCallExpression() && path.get('callee').toString() === 'Math.max') return 'ignored by call rule';
    return undefined;
  }
}
CallIgnorer.inject = [];
export const strykerPlugins = [{ kind: 'Ignore', name: 'call-ignorer', injectableClass: CallIgnorer }];
