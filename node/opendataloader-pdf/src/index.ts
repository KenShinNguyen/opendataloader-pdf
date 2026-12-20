import { spawn } from 'child_process';
import * as path from 'path';
import * as fs from 'fs';
import * as os from 'os';
import { randomBytes } from 'crypto';
import { StringDecoder } from 'string_decoder';
import { fileURLToPath } from 'url';

// Re-export types and utilities from auto-generated file
export type { ConvertOptions } from './convert-options.generated.js';
export { buildArgs } from './convert-options.generated.js';
import type { ConvertOptions } from './convert-options.generated.js';
import { buildArgs } from './convert-options.generated.js';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);

const JAR_NAME = 'opendataloader-pdf-cli.jar';

interface JarExecutionOptions {
  /**
   * When true, forwards Java's stdout and stderr chunks to the parent
   * process in real time as well as accumulating them. Used by the bundled
   * CLI so long-running conversions show progress as it happens.
   */
  streamOutput?: boolean;
}

/**
 * Environment for the Java subprocess, or undefined to inherit unchanged.
 *
 * On Linux the JVM decodes command-line arguments and file names with the
 * locale's codeset. Under a non-UTF-8 locale (LANG unset, "C" or "POSIX" — the
 * default in most Docker images, cron jobs and CI runners) every non-ASCII
 * character in a path becomes '?', so a file such as "Báo cáo tài chính.pdf"
 * is reported as not found. Node itself handles such paths, so the mismatch
 * only bites the Java side; run it under C.UTF-8 in that case. macOS JVMs
 * always use UTF-8, and Windows does not use the POSIX locale variables.
 *
 * @internal exported for tests
 */
export function _javaEnv(
  env: Record<string, string | undefined> = process.env,
  platform: string = process.platform,
): Record<string, string | undefined> | undefined {
  if (platform !== 'linux') return undefined;
  const effective = env.LC_ALL || env.LC_CTYPE || env.LANG || '';
  if (/utf-?8/i.test(effective)) return undefined;
  return { ...env, LC_ALL: 'C.UTF-8' };
}

/**
 * Path of a native executable of the CLI (from a GitHub release archive). When
 * set, it runs instead of the bundled JAR, so Java is not needed.
 */
const NATIVE_ENV = 'OPENDATALOADER_PDF_NATIVE';

/**
 * The native executable named by OPENDATALOADER_PDF_NATIVE, if any.
 *
 * @internal exported for tests
 */
export function _nativeExecutable(
  env: Record<string, string | undefined> = process.env,
): string | undefined {
  const file = env[NATIVE_ENV];
  if (!file) return undefined;
  if (!fs.existsSync(file)) {
    throw new Error(
      `${NATIVE_ENV} is set to ${JSON.stringify(file)}, which does not exist. Point it at the ` +
        'opendataloader-pdf executable from a release archive, or unset it to use Java.',
    );
  }
  return file;
}

/** Names a UTF-8 JSON file holding the JAR's arguments (read by WrapperArguments). */
const ARGS_FILE_ENV = 'OPENDATALOADER_PDF_ARGS_FILE';

/**
 * Make the JVM write stdout/stderr as UTF-8 on every OS: both streams are
 * decoded as UTF-8 below, but on Windows the JVM would otherwise encode them
 * with the ANSI code page, turning Vietnamese file names in log lines into
 * '?'. file.encoding covers Java 11-17, stdout/stderr.encoding Java 18+.
 */
const UTF8_JVM_OPTIONS = [
  '-Dfile.encoding=UTF-8',
  '-Dstdout.encoding=UTF-8',
  '-Dstderr.encoding=UTF-8',
];

/**
 * Bypass command-line encoding and size limits for a single CLI run.
 *
 * @internal exported for tests
 */
export function _needsArgsFile(args: string[], platform: string = process.platform): boolean {
  if (platform === 'win32') {
    // The Java launcher loses non-ASCII characters. Allow worst-case
    // quoting and leave room for the launcher/JAR in 32,767 characters.
    // eslint-disable-next-line no-control-regex
    if (args.some((arg) => /[^\x00-\x7f]/.test(arg))) return true;
    return args.reduce((size, arg) => size + 2 * arg.length + 3, 0) > 28 * 1024;
  }

  // Budget a terminator and 64-bit argv pointer per entry, with headroom
  // for the environment and JVM flags on systems with a 128 KiB ARG_MAX.
  return args.reduce((size, arg) => size + Buffer.byteLength(arg) + 9, 0) > 96 * 1024;
}

/**
 * Arguments and environment to start the JAR with. For large batches and
 * non-ASCII arguments on Windows, the arguments go to a temporary UTF-8 JSON
 * file instead, the JAR is started with no arguments, and the file is named in
 * an environment variable: the JVM reads environment variables through the
 * wide-character API, so the path keeps every character even when the temp
 * folder is under a Vietnamese user name. `cleanup` removes the file.
 */
function prepareJarArguments(
  args: string[],
  env: Record<string, string | undefined> | undefined,
): { args: string[]; env: Record<string, string | undefined> | undefined; cleanup: () => void } {
  if (!_needsArgsFile(args)) {
    return { args, env, cleanup: () => {} };
  }
  const file = path.join(
    os.tmpdir(),
    `opendataloader-args-${process.pid}-${randomBytes(6).toString('hex')}.json`,
  );
  const cleanup = () => {
    try {
      fs.unlinkSync(file);
    } catch {
      // already gone
    }
  };
  // Only clean up files we created, including partial writes on a full disk.
  const fd = fs.openSync(file, 'wx', 0o600);
  try {
    try {
      fs.writeFileSync(fd, JSON.stringify(args), 'utf8');
    } finally {
      fs.closeSync(fd);
    }
  } catch (err) {
    cleanup();
    throw err;
  }
  return { args: [], env: { ...(env ?? process.env), [ARGS_FILE_ENV]: file }, cleanup };
}

function executeJar(args: string[], executionOptions: JarExecutionOptions = {}): Promise<string> {
  const { streamOutput = false } = executionOptions;

  return new Promise((resolve, reject) => {
    let native: string | undefined;
    try {
      native = _nativeExecutable();
    } catch (err) {
      return reject(err);
    }

    let command: string;
    let commandArgs: string[];
    let jarArgs: ReturnType<typeof prepareJarArguments>;
    if (native) {
      // The executable is built with UTF-8 file-name and console encodings
      // whatever the locale, so it needs no JVM options or locale override.
      // Windows still mangles a non-ASCII command line, so such arguments
      // travel through the same UTF-8 file.
      try {
        jarArgs = prepareJarArguments(args, undefined);
      } catch (err) {
        return reject(err);
      }
      command = native;
      commandArgs = jarArgs.args;
    } else {
      const jarPath = path.join(__dirname, '..', 'lib', JAR_NAME);

      if (!fs.existsSync(jarPath)) {
        return reject(
          new Error(`JAR file not found at ${jarPath}. Please run the build script first.`),
        );
      }

      command = 'java';
      // Force headless AWT so macOS doesn't surface a Dock icon (and steal focus)
      // every time the JVM touches ImageIO/PDFBox rendering. Safe on all OSes —
      // the CLI never opens a UI window, only manipulates BufferedImages.
      try {
        jarArgs = prepareJarArguments(args, _javaEnv());
      } catch (err) {
        return reject(err);
      }
      commandArgs = [
        '-Djava.awt.headless=true',
        '-Dapple.awt.UIElement=true',
        ...UTF8_JVM_OPTIONS,
        '-jar',
        jarPath,
        ...jarArgs.args,
      ];
    }

    const javaEnv = jarArgs.env;
    let javaProcess;
    try {
      javaProcess = javaEnv ? spawn(command, commandArgs, { env: javaEnv }) : spawn(command, commandArgs);
    } catch (err) {
      jarArgs.cleanup();
      return reject(err);
    }

    let stdout = '';
    let stderr = '';
    // StringDecoder buffers incomplete multi-byte UTF-8 sequences across
    // chunk boundaries — Buffer.toString() alone would emit replacement
    // characters when, e.g., a 3-byte Korean codepoint splits across two
    // 'data' events. One decoder per stream so they don't share state.
    const stdoutDecoder = new StringDecoder('utf8');
    const stderrDecoder = new StringDecoder('utf8');

    javaProcess.stdout.on('data', (data: Buffer) => {
      const chunk = stdoutDecoder.write(data);
      if (chunk.length === 0) return;
      if (streamOutput) {
        // Stream-only: don't also accumulate, or a multi-hour conversion
        // would buffer its entire (potentially gigabyte) stdout in memory
        // for no consumer.
        process.stdout.write(chunk);
      } else {
        stdout += chunk;
      }
    });

    javaProcess.stderr.on('data', (data: Buffer) => {
      const chunk = stderrDecoder.write(data);
      if (chunk.length === 0) return;
      if (streamOutput) {
        process.stderr.write(chunk);
      }
      // stderr is always accumulated (progress logs are small and we need
      // them for error messages on non-zero exit).
      stderr += chunk;
    });

    javaProcess.on('close', (code) => {
      jarArgs.cleanup();
      // Flush any trailing bytes the decoder is still holding (always emit
      // them — if we drop them on error paths, error messages with non-ASCII
      // characters lose their tail).
      const stdoutTail = stdoutDecoder.end();
      const stderrTail = stderrDecoder.end();
      if (stdoutTail.length > 0) {
        if (streamOutput) {
          process.stdout.write(stdoutTail);
        } else {
          stdout += stdoutTail;
        }
      }
      if (stderrTail.length > 0) {
        if (streamOutput) process.stderr.write(stderrTail);
        stderr += stderrTail;
      }

      if (code === 0) {
        resolve(stdout);
      } else {
        const errorOutput = stderr || stdout;
        const error = new Error(
          `The opendataloader-pdf CLI exited with code ${code}.\n\n${errorOutput}`,
        );
        // Tag so the CLI can suppress re-printing this message — Java's
        // stderr was already streamed live to the parent in CLI mode, and
        // re-printing risks leaking anything sensitive Java logged
        // (e.g. a --password value echoed by an underlying library).
        (error as Error & { isJavaExit?: boolean }).isJavaExit = true;
        reject(error);
      }
    });

    javaProcess.on('error', (err: Error) => {
      jarArgs.cleanup();
      if (err.message.includes('ENOENT') && !native) {
        reject(
          new Error(
            "'java' command not found. Please ensure Java is installed and in your system's PATH, " +
              `or set ${NATIVE_ENV} to a native opendataloader-pdf executable ` +
              '(from the GitHub release archives) to run without Java.',
          ),
        );
      } else {
        reject(err);
      }
    });
  });
}

function buildJarArgs(
  inputPaths: string | string[],
  options: ConvertOptions,
): string[] | Error {
  const inputList = Array.isArray(inputPaths) ? inputPaths : [inputPaths];
  if (inputList.length === 0) {
    return new Error('At least one input path must be provided.');
  }

  for (const input of inputList) {
    if (!fs.existsSync(input)) {
      return new Error(`Input file or folder not found: ${input}`);
    }
  }

  return [...inputList, ...buildArgs(options)];
}

export function convert(
  inputPaths: string | string[],
  options: ConvertOptions = {},
): Promise<string> {
  const argsOrError = buildJarArgs(inputPaths, options);
  if (argsOrError instanceof Error) {
    return Promise.reject(argsOrError);
  }
  // Library API: never streams to the parent process. Returns the full stdout
  // string so callers can do `const out = await convert(...)` without surprise
  // side-effects on process.stdout / process.stderr.
  return executeJar(argsOrError, { streamOutput: false });
}

/**
 * Internal entry point used by the bundled CLI. Streams Java's stdout and
 * stderr to the parent process in real time (so long-running conversions like
 * hybrid mode show progress as it happens) and resolves without a stdout
 * payload — preventing the caller from re-printing what was already streamed.
 *
 * Not part of the public API: do not import this from application code. Use
 * {@link convert} instead.
 *
 * @internal
 */
export async function _runForCli(
  inputPaths: string | string[],
  options: ConvertOptions = {},
): Promise<void> {
  const argsOrError = buildJarArgs(inputPaths, options);
  if (argsOrError instanceof Error) {
    throw argsOrError;
  }
  await executeJar(argsOrError, { streamOutput: true });
}

/**
 * @deprecated Use `convert()` and `ConvertOptions` instead. This function will be removed in a future version.
 */
export interface RunOptions {
  outputFolder?: string;
  password?: string;
  replaceInvalidChars?: string;
  generateMarkdown?: boolean;
  generateHtml?: boolean;
  generateAnnotatedPdf?: boolean;
  keepLineBreaks?: boolean;
  contentSafetyOff?: string;
  htmlInMarkdown?: boolean;
  addImageToMarkdown?: boolean;
  noJson?: boolean;
  debug?: boolean;
  useStructTree?: boolean;
}

/**
 * @deprecated Use `convert()` instead. This function will be removed in a future version.
 */
export function run(inputPath: string, options: RunOptions = {}): Promise<string> {
  console.warn(
    'Warning: run() is deprecated and will be removed in a future version. Use convert() instead.',
  );

  // Build format array based on legacy boolean options
  const formats: string[] = [];
  if (!options.noJson) {
    formats.push('json');
  }
  if (options.generateMarkdown) {
    if (options.addImageToMarkdown) {
      formats.push('markdown-with-images');
    } else if (options.htmlInMarkdown) {
      formats.push('markdown-with-html');
    } else {
      formats.push('markdown');
    }
  }
  if (options.generateHtml) {
    formats.push('html');
  }
  if (options.generateAnnotatedPdf) {
    formats.push('pdf');
  }

  return convert(inputPath, {
    outputDir: options.outputFolder,
    password: options.password,
    replaceInvalidChars: options.replaceInvalidChars,
    keepLineBreaks: options.keepLineBreaks,
    contentSafetyOff: options.contentSafetyOff,
    useStructTree: options.useStructTree,
    format: formats.length > 0 ? formats : undefined,
    quiet: !options.debug,
  });
}
