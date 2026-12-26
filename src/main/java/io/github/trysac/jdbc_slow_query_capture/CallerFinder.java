package io.github.trysac.jdbc_slow_query_capture;

/** Finds the application code frame that called into this library. */
final class CallerFinder {

  private CallerFinder() {}

  /** Returns the first stack frame outside this package and outside java/javax/jdk packages. */
  static String findCaller() {
    StackTraceElement[] stack = Thread.currentThread().getStackTrace();
    for (StackTraceElement element : stack) {
      String className = element.getClassName();
      if (isWrapperClass(className)) {
        continue;
      }
      if (className.startsWith("java.")
          || className.startsWith("javax.")
          || className.startsWith("jdk.")) {
        continue;
      }
      return format(element);
    }
    return "unknown";
  }

  private static boolean isWrapperClass(String className) {
    return className.equals(CallerFinder.class.getName())
        || className.startsWith(CallerFinder.class.getName() + "$")
        || className.equals(SlowQueryDataSource.class.getName())
        || className.startsWith(SlowQueryDataSource.class.getName() + "$")
        || className.equals(TimingHandler.class.getName())
        || className.startsWith(TimingHandler.class.getName() + "$")
        || className.contains("$Proxy");
  }

  private static String format(StackTraceElement element) {
    String className = element.getClassName();
    String methodName = element.getMethodName();
    String fileName = element.getFileName();
    int lineNumber = element.getLineNumber();
    if (fileName != null && lineNumber >= 0) {
      return className + "." + methodName + "(" + fileName + ":" + lineNumber + ")";
    }
    return className + "." + methodName;
  }
}
