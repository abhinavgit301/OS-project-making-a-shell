import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Scanner;
import java.util.Set;

public class Main {

    private static final Set<String> BUILTINS =
            Set.of("echo", "exit", "type", "pwd", "cd", "jobs");

    private static class Job {
        int id;
        long pid;
        String command;
        String status;
        Process process;

        Job(int id, long pid, String command, String status, Process process) {
            this.id = id;
            this.pid = pid;
            this.command = command;
            this.status = status;
            this.process = process;
        }
    }

    private static List<Job> backgroundJobs = new ArrayList<>();
    private static Path currentDirectory;

    public static void main(String[] args) {
        Scanner scanner = new Scanner(System.in);

        currentDirectory =
                Paths.get(System.getProperty("user.dir"))
                        .toAbsolutePath()
                        .normalize();

        while (true) {
            String reaped = checkAndReapJobs(false);
            if (!reaped.isEmpty()) {
                System.out.print(reaped);
            }

            System.out.print("$ ");

            if (!scanner.hasNextLine()) {
                break;
            }

            String input = scanner.nextLine();

            if (input.trim().isEmpty()) {
                continue;
            }

            List<String> parts = parseCommand(input);

            if (parts.isEmpty()) {
                continue;
            }

            String outputFile = null;
            String errorFile = null;
            boolean appendOutput = false;
            boolean appendError = false;

            for (int i = 0; i < parts.size(); i++) {
                String token = parts.get(i);

                if ((token.equals(">") || token.equals("1>")) && i + 1 < parts.size()) {
                    outputFile = parts.get(i + 1);
                    appendOutput = false;
                    parts.remove(i + 1);
                    parts.remove(i);
                    i--;
                } 
                else if ((token.equals(">>") || token.equals("1>>")) && i + 1 < parts.size()) {
                    outputFile = parts.get(i + 1);
                    appendOutput = true;
                    parts.remove(i + 1);
                    parts.remove(i);
                    i--;
                }
                else if ((token.equals("2>") || token.equals("2>>")) && i + 1 < parts.size()) {
                    errorFile = parts.get(i + 1);
                    appendError = token.equals("2>>");
                    parts.remove(i + 1);
                    parts.remove(i);
                    i--;
                }
            }

            if (parts.isEmpty()) {
                continue;
            }

            boolean isBackground = false;
            if (parts.get(parts.size() - 1).equals("&")) {
                isBackground = true;
                parts.remove(parts.size() - 1);
            }

            if (parts.isEmpty()) {
                continue;
            }

            initializeFile(outputFile, appendOutput);
            initializeFile(errorFile, appendError);

            // --- MULTI-STAGE PIPELINE LOGIC START ---
            List<List<String>> pipelineParts = new ArrayList<>();
            List<String> currentCmd = new ArrayList<>();
            for (String part : parts) {
                if (part.equals("|")) {
                    if (!currentCmd.isEmpty()) {
                        pipelineParts.add(currentCmd);
                        currentCmd = new ArrayList<>();
                    }
                } else {
                    currentCmd.add(part);
                }
            }
            if (!currentCmd.isEmpty()) {
                pipelineParts.add(currentCmd);
            }

            if (pipelineParts.size() > 1) {
                List<Object> blocks = new ArrayList<>();
                List<List<String>> currentExt = new ArrayList<>();
                
                // Segment commands into Builtins and External contiguous blocks
                for (List<String> cmd : pipelineParts) {
                    if (BUILTINS.contains(cmd.get(0))) {
                        if (!currentExt.isEmpty()) {
                            blocks.add(currentExt);
                            currentExt = new ArrayList<>();
                        }
                        blocks.add(cmd);
                    } else {
                        currentExt.add(cmd);
                    }
                }
                if (!currentExt.isEmpty()) {
                    blocks.add(currentExt);
                }

                File tempInputFile = null;

                for (int b = 0; b < blocks.size(); b++) {
                    Object block = blocks.get(b);
                    boolean isLastBlock = (b == blocks.size() - 1);
                    boolean isFirstBlock = (b == 0);

                    if (block instanceof List<?> && !((List<?>) block).isEmpty() && ((List<?>) block).get(0) instanceof String) {
                        // BUILTIN BLOCK
                        @SuppressWarnings("unchecked")
                        List<String> cmd = (List<String>) block;
                        String resultStr = executeBuiltinToString(cmd);

                        if (isLastBlock) {
                            boolean isError = false;
                            if (cmd.get(0).equals("cd") && resultStr.startsWith("cd: ")) isError = true;
                            if (cmd.get(0).equals("type") && resultStr.endsWith(": not found" + System.lineSeparator())) isError = true;

                            if (isError && errorFile != null) {
                                writeError(resultStr, errorFile, appendError);
                            } else if (!isError && outputFile != null) {
                                writeOutput(resultStr, outputFile, appendOutput);
                            } else {
                                System.out.print(resultStr);
                            }
                        } else {
                            // Output piped to next block: save output to temp file
                            try {
                                tempInputFile = File.createTempFile("shell_in", ".tmp");
                                tempInputFile.deleteOnExit();
                                Files.write(tempInputFile.toPath(), resultStr.getBytes());
                            } catch (IOException e) {
                                e.printStackTrace();
                            }
                        }
                    } else {
                        // EXTERNAL BLOCK (Supports N chained external commands)
                        @SuppressWarnings("unchecked")
                        List<List<String>> extCmds = (List<List<String>>) block;
                        
                        boolean missingCommand = false;
                        for (List<String> cmd : extCmds) {
                            if (findExecutable(cmd.get(0)) == null) {
                                String error = cmd.get(0) + ": command not found" + System.lineSeparator();
                                if (isLastBlock && errorFile != null) {
                                    writeError(error, errorFile, appendError);
                                } else {
                                    System.out.print(error);
                                }
                                missingCommand = true;
                                break;
                            }
                        }
                        if (missingCommand) {
                            continue; 
                        }

                        List<ProcessBuilder> builders = new ArrayList<>();
                        for (List<String> cmd : extCmds) {
                            ProcessBuilder pb = new ProcessBuilder(cmd);
                            pb.directory(currentDirectory.toFile());
                            builders.add(pb);
                        }

                        ProcessBuilder first = builders.get(0);
                        ProcessBuilder last = builders.get(builders.size() - 1);

                        // Attach the input
                        if (tempInputFile != null) {
                            first.redirectInput(tempInputFile);
                        } else if (isFirstBlock) {
                            first.redirectInput(ProcessBuilder.Redirect.INHERIT);
                        } else {
                            try {
                                // Previous block generated no output / was discarded. Wire to empty stream
                                File emptyTemp = File.createTempFile("shell_empty", ".tmp");
                                emptyTemp.deleteOnExit();
                                first.redirectInput(emptyTemp);
                            } catch (IOException e) {
                                e.printStackTrace();
                            }
                        }

                        // Attach the output
                        if (isLastBlock) {
                            if (outputFile != null) {
                                if (appendOutput) {
                                    last.redirectOutput(ProcessBuilder.Redirect.appendTo(new File(outputFile)));
                                } else {
                                    last.redirectOutput(new File(outputFile));
                                }
                            } else {
                                last.redirectOutput(ProcessBuilder.Redirect.INHERIT);
                            }
                        } else {
                            // Up-stream of a builtin -> discarding output cleanly mimics closed stream behaviors here
                            last.redirectOutput(ProcessBuilder.Redirect.DISCARD);
                        }

                        // Configure Standard Errors
                        for (int j = 0; j < builders.size(); j++) {
                            if (isLastBlock && j == builders.size() - 1 && errorFile != null) {
                                if (appendError) {
                                    builders.get(j).redirectError(ProcessBuilder.Redirect.appendTo(new File(errorFile)));
                                } else {
                                    builders.get(j).redirectError(new File(errorFile));
                                }
                            } else {
                                builders.get(j).redirectError(ProcessBuilder.Redirect.INHERIT);
                            }
                        }

                        try {
                            List<Process> processes = ProcessBuilder.startPipeline(builders);
                            Process lastProcess = processes.get(processes.size() - 1);

                            if (isLastBlock && isBackground) {
                                int newJobId = 1;
                                for (Job job : backgroundJobs) {
                                    if (job.id >= newJobId) {
                                        newJobId = job.id + 1;
                                    }
                                }
                                System.out.println("[" + newJobId + "] " + lastProcess.pid());
                                backgroundJobs.add(new Job(newJobId, lastProcess.pid(), input.trim(), "Running", lastProcess));
                            } else {
                                // Properly wait on ALL spawned pipeline components
                                for (Process p : processes) {
                                    p.waitFor();
                                }
                            }
                        } catch (Exception e) {
                            e.printStackTrace();
                        }
                    }
                }
                continue;
            }
            // --- MULTI-STAGE PIPELINE LOGIC END ---

            String command = parts.get(0);

            if (command.equals("exit")) {
                break;
            } else if (BUILTINS.contains(command)) {
                
                String resultStr = executeBuiltinToString(parts);
                
                if (!resultStr.isEmpty()) {
                    boolean isError = false;
                    if (command.equals("cd") && resultStr.startsWith("cd: ")) isError = true;
                    if (command.equals("type") && resultStr.endsWith(": not found" + System.lineSeparator())) isError = true;

                    if (isError && errorFile != null) {
                        writeError(resultStr, errorFile, appendError);
                    } else if (!isError && outputFile != null) {
                        writeOutput(resultStr, outputFile, appendOutput);
                    } else {
                        System.out.print(resultStr);
                    }
                }

            } else {

                if (findExecutable(command) != null) {

                    try {
                        ProcessBuilder pb = new ProcessBuilder(parts);
                        pb.directory(currentDirectory.toFile());

                        if (outputFile != null) {
                            if (appendOutput) {
                                pb.redirectOutput(ProcessBuilder.Redirect.appendTo(new File(outputFile)));
                            } else {
                                pb.redirectOutput(new File(outputFile));
                            }
                        } else {
                            pb.redirectOutput(ProcessBuilder.Redirect.INHERIT);
                        }

                        if (errorFile != null) {
                            if (appendError) {
                                pb.redirectError(ProcessBuilder.Redirect.appendTo(new File(errorFile)));
                            } else {
                                pb.redirectError(new File(errorFile));
                            }
                        } else {
                            pb.redirectError(ProcessBuilder.Redirect.INHERIT);
                        }

                        Process process = pb.start();
                        
                        if (isBackground) {
                            int newJobId = 1;
                            for (Job job : backgroundJobs) {
                                if (job.id >= newJobId) {
                                    newJobId = job.id + 1;
                                }
                            }
                            System.out.println("[" + newJobId + "] " + process.pid());
                            backgroundJobs.add(new Job(newJobId, process.pid(), input.trim(), "Running", process));
                        } else {
                            process.waitFor();
                        }

                    } catch (Exception e) {
                        e.printStackTrace();
                    }

                } else {
                    String error = command + ": command not found";
                    if (errorFile != null) {
                        writeError(error + System.lineSeparator(), errorFile, appendError);
                    } else {
                        System.out.println(error);
                    }
                }
            }
        }

        scanner.close();
    }

    // Helper: Evaluates a Built-in standard output/error to a string representation 
    private static String executeBuiltinToString(List<String> parts) {
        String command = parts.get(0);
        if (command.equals("echo")) {
            if (parts.size() > 1) {
                return String.join(" ", parts.subList(1, parts.size())) + System.lineSeparator();
            }
            return System.lineSeparator();
        } else if (command.equals("pwd")) {
            return currentDirectory.toString() + System.lineSeparator();
        } else if (command.equals("type")) {
            if (parts.size() < 2) return "";
            String target = parts.get(1);
            if (BUILTINS.contains(target)) {
                return target + " is a shell builtin" + System.lineSeparator();
            } else {
                String executablePath = findExecutable(target);
                if (executablePath != null) {
                    return target + " is " + executablePath + System.lineSeparator();
                } else {
                    return target + ": not found" + System.lineSeparator();
                }
            }
        } else if (command.equals("cd")) {
            if (parts.size() >= 2) {
                String targetDir = parts.get(1);
                Path newPath;

                if (targetDir.equals("~")) {
                    newPath = Paths.get(System.getenv("HOME"));
                } else if (Paths.get(targetDir).isAbsolute()) {
                    newPath = Paths.get(targetDir).normalize();
                } else {
                    newPath = currentDirectory.resolve(targetDir).normalize();
                }

                if (Files.exists(newPath) && Files.isDirectory(newPath)) {
                    currentDirectory = newPath;
                } else {
                    return "cd: " + targetDir + ": No such file or directory" + System.lineSeparator();
                }
            }
            return "";
        } else if (command.equals("jobs")) {
            return checkAndReapJobs(true);
        } else if (command.equals("exit")) {
            return ""; // In a pipeline, exit acts as a sub-shell no-op 
        }
        return "";
    }

    private static String checkAndReapJobs(boolean printAll) {
        StringBuilder sb = new StringBuilder();
        
        for (Job job : backgroundJobs) {
            if (job.status.equals("Running") && !job.process.isAlive()) {
                job.status = "Done";
                if (job.command.endsWith("&")) {
                    job.command = job.command.substring(0, job.command.lastIndexOf("&")).trim();
                }
            }
        }
        
        for (int j = 0; j < backgroundJobs.size(); j++) {
            Job job = backgroundJobs.get(j);
            
            String marker = "+";
            if (backgroundJobs.size() > 1) {
                if (j == backgroundJobs.size() - 1) marker = "+";
                else if (j == backgroundJobs.size() - 2) marker = "-";
                else marker = " ";
            }
            
            if (printAll || job.status.equals("Done")) {
                sb.append(String.format("[%d]%s  %-24s%s", job.id, marker, job.status, job.command))
                  .append(System.lineSeparator());
            }
        }

        backgroundJobs.removeIf(job -> job.status.equals("Done"));
        return sb.toString();
    }

    private static void initializeFile(String filePath, boolean append) {
        if (filePath == null) return;
        try {
            File file = new File(filePath);
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs(); 
            }
            new FileWriter(file, append).close(); 
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static void writeOutput(String text, String outputFile, boolean append) {
        try {
            PrintWriter writer = new PrintWriter(new FileWriter(outputFile, append));
            writer.print(text);
            writer.close();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static void writeError(String text, String errorFile, boolean append) {
        try {
            PrintWriter writer = new PrintWriter(new FileWriter(errorFile, append));
            writer.print(text);
            writer.close();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static String findExecutable(String command) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null || pathEnv.isEmpty()) return null;

        String[] directories = pathEnv.split(File.pathSeparator);
        for (String dir : directories) {
            Path candidate = Paths.get(dir, command);
            if (Files.exists(candidate) && Files.isExecutable(candidate)) {
                return candidate.toString();
            }
        }
        return null;
    }

    private static List<String> parseCommand(String input) {
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();

        boolean inSingleQuotes = false;
        boolean inDoubleQuotes = false;

        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);

            if (inSingleQuotes) {
                if (c == '\'') inSingleQuotes = false;
                else current.append(c);
                continue;
            }

            if (inDoubleQuotes) {
                if (c == '"') {
                    inDoubleQuotes = false;
                    continue;
                }
                if (c == '\\' && i + 1 < input.length()) {
                    char next = input.charAt(i + 1);
                    if (next == '"' || next == '\\') {
                        current.append(next);
                        i++;
                    } else {
                        current.append('\\');
                        current.append(next);
                        i++;
                    }
                    continue;
                }
                current.append(c);
                continue;
            }

            if (c == '\\') {
                if (i + 1 < input.length()) {
                    current.append(input.charAt(i + 1));
                    i++;
                }
                continue;
            }

            if (c == '\'') {
                inSingleQuotes = true;
                continue;
            }

            if (c == '"') {
                inDoubleQuotes = true;
                continue;
            }

            if (c == '>') {
                if (current.length() > 0) {
                    tokens.add(current.toString());
                    current.setLength(0);
                }

                if (i + 1 < input.length() && input.charAt(i + 1) == '>') {
                    tokens.add(">>");
                    i++;
                } else {
                    tokens.add(">");
                }
                continue;
            }

            if (c == '|') {
                if (current.length() > 0) {
                    tokens.add(current.toString());
                    current.setLength(0);
                }
                tokens.add("|");
                continue;
            }

            if (Character.isWhitespace(c)) {
                if (current.length() > 0) {
                    tokens.add(current.toString());
                    current.setLength(0);
                }
                continue;
            }
            current.append(c);
        }

        if (current.length() > 0) tokens.add(current.toString());

        for (int i = 0; i < tokens.size() - 1; i++) {
            String currentToken = tokens.get(i);
            if ((currentToken.equals("1") || currentToken.equals("2"))
                    && (tokens.get(i + 1).equals(">") || tokens.get(i + 1).equals(">>"))) {
                tokens.set(i, currentToken + tokens.get(i + 1));
                tokens.remove(i + 1);
                i--;
            }
        }
        return tokens;
    }
}