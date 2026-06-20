import java.io.File;
import java.io.FileWriter;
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

    // Class to represent a background job, holding the actual Process reference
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

    // List to keep track of running background jobs
    private static List<Job> backgroundJobs = new ArrayList<>();

    public static void main(String[] args) {
        Scanner scanner = new Scanner(System.in);

        Path currentDirectory =
                Paths.get(System.getProperty("user.dir"))
                        .toAbsolutePath()
                        .normalize();

        while (true) {
            // Automatic reaping happens right before every prompt
            checkAndReapJobs(false, null, false);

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

                if ((token.equals(">") || token.equals("1>"))
                        && i + 1 < parts.size()) {

                    outputFile = parts.get(i + 1);
                    appendOutput = false;

                    parts.remove(i + 1);
                    parts.remove(i);
                    i--;
                } 
                else if ((token.equals(">>") || token.equals("1>>"))
                        && i + 1 < parts.size()) {

                    outputFile = parts.get(i + 1);
                    appendOutput = true;

                    parts.remove(i + 1);
                    parts.remove(i);
                    i--;
                }
                else if ((token.equals("2>") || token.equals("2>>"))
                        && i + 1 < parts.size()) {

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

            // Check if command should run in the background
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

            // --- PIPELINE LOGIC START ---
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

            // If there's a pipeline (more than 1 command separated by |)
            if (pipelineParts.size() > 1) {
                List<ProcessBuilder> builders = new ArrayList<>();
                for (List<String> cmd : pipelineParts) {
                    ProcessBuilder pb = new ProcessBuilder(cmd);
                    pb.directory(currentDirectory.toFile());
                    builders.add(pb);
                }

                ProcessBuilder first = builders.get(0);
                ProcessBuilder last = builders.get(builders.size() - 1);

                // Make sure the first command can read from the shell's standard input
                first.redirectInput(ProcessBuilder.Redirect.INHERIT);

                // Set standard output redirection on the final command in the pipeline
                if (outputFile != null) {
                    if (appendOutput) {
                        last.redirectOutput(ProcessBuilder.Redirect.appendTo(new File(outputFile)));
                    } else {
                        last.redirectOutput(new File(outputFile));
                    }
                } else {
                    last.redirectOutput(ProcessBuilder.Redirect.INHERIT);
                }

                // Set error redirection (default inherit for all, redirect the last one if requested)
                for (int j = 0; j < builders.size(); j++) {
                    if (j == builders.size() - 1 && errorFile != null) {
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
                    // Java natively manages the pipes between the process builders
                    List<Process> processes = ProcessBuilder.startPipeline(builders);
                    Process lastProcess = processes.get(processes.size() - 1);

                    if (isBackground) {
                        int newJobId = 1;
                        for (Job job : backgroundJobs) {
                            if (job.id >= newJobId) {
                                newJobId = job.id + 1;
                            }
                        }
                        System.out.println("[" + newJobId + "] " + lastProcess.pid());
                        backgroundJobs.add(new Job(newJobId, lastProcess.pid(), input.trim(), "Running", lastProcess));
                    } else {
                        // Wait for all piped processes to finish
                        for (Process p : processes) {
                            p.waitFor();
                        }
                    }
                } catch (Exception e) {
                    e.printStackTrace();
                }

                continue; // End iteration, wait for next prompt
            }
            // --- PIPELINE LOGIC END ---

            String command = parts.get(0);

            if (command.equals("exit")) {
                break;
            } else if (command.equals("jobs")) {
                
                // Reaping explicitly triggered by jobs builtin
                checkAndReapJobs(true, outputFile, appendOutput);

            } else if (command.equals("echo")) {

                String result = "";

                if (parts.size() > 1) {
                    result = String.join(" ", parts.subList(1, parts.size()));
                }

                if (outputFile != null) {
                    writeOutput(result + System.lineSeparator(), outputFile, appendOutput);
                } else {
                    System.out.println(result);
                }
            } else if (command.equals("pwd")) {

                String result = currentDirectory.toString();

                if (outputFile != null) {
                    writeOutput(result + System.lineSeparator(), outputFile, appendOutput);
                } else {
                    System.out.println(result);
                }
            } else if (command.equals("cd")) {

                if (parts.size() < 2) {
                    continue;
                }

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

                    String error =
                            "cd: " + targetDir + ": No such file or directory";

                    if (errorFile != null) {
                        writeError(error + System.lineSeparator(), errorFile, appendError);
                    } else {
                        System.out.println(error);
                    }
                }
            } else if (command.equals("type")) {

                if (parts.size() < 2) {
                    continue;
                }

                String target = parts.get(1);
                String result;
                boolean isError = false;

                if (BUILTINS.contains(target)) {
                    result = target + " is a shell builtin";
                } else {

                    String executablePath = findExecutable(target);

                    if (executablePath != null) {
                        result = target + " is " + executablePath;
                    } else {
                        result = target + ": not found";
                        isError = true;
                    }
                }

                if (isError) {

                    if (errorFile != null) {
                        writeError(result + System.lineSeparator(), errorFile, appendError);
                    } else {
                        System.out.println(result);
                    }

                } else {

                    if (outputFile != null) {
                        writeOutput(result + System.lineSeparator(), outputFile, appendOutput);
                    } else {
                        System.out.println(result);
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
                            pb.redirectOutput(
                                    ProcessBuilder.Redirect.INHERIT);
                        }

                        if (errorFile != null) {
                            if (appendError) {
                                pb.redirectError(ProcessBuilder.Redirect.appendTo(new File(errorFile)));
                            } else {
                                pb.redirectError(new File(errorFile));
                            }
                        } else {
                            pb.redirectError(
                                    ProcessBuilder.Redirect.INHERIT);
                        }

                        Process process = pb.start();
                        
                        if (isBackground) {
                            // Calculate the new job ID: max(job.id) + 1
                            int newJobId = 1;
                            for (Job job : backgroundJobs) {
                                if (job.id >= newJobId) {
                                    newJobId = job.id + 1;
                                }
                            }
                            
                            // Print job details, track job, and DO NOT wait
                            System.out.println("[" + newJobId + "] " + process.pid());
                            // Store the reference to `process` so we can check it later
                            backgroundJobs.add(new Job(newJobId, process.pid(), input.trim(), "Running", process));
                        } else {
                            // If running in foreground, block and wait for completion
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

    // Helper method to check statuses, build formatting, output results, and reap the finished jobs 
    private static void checkAndReapJobs(boolean printAll, String outputFile, boolean appendOutput) {
        StringBuilder sb = new StringBuilder();
        
        // 1. Update statuses of all background jobs to check if they have exited
        for (Job job : backgroundJobs) {
            if (job.status.equals("Running") && !job.process.isAlive()) {
                job.status = "Done";
                // Strip trailing '&' if present
                if (job.command.endsWith("&")) {
                    job.command = job.command.substring(0, job.command.lastIndexOf("&")).trim();
                }
            }
        }
        
        // 2. Build output matching the required format and markers based on CURRENT list state
        for (int j = 0; j < backgroundJobs.size(); j++) {
            Job job = backgroundJobs.get(j);
            
            String marker = "+";
            if (backgroundJobs.size() > 1) {
                if (j == backgroundJobs.size() - 1) {
                    marker = "+";
                } else if (j == backgroundJobs.size() - 2) {
                    marker = "-";
                } else {
                    marker = " ";
                }
            }
            
            // Only print if triggered explicitly by `jobs` OR if the job is actually Done
            if (printAll || job.status.equals("Done")) {
                sb.append(String.format("[%d]%s  %-24s%s", job.id, marker, job.status, job.command))
                  .append(System.lineSeparator());
            }
        }

        if (sb.length() > 0) {
            if (outputFile != null) {
                writeOutput(sb.toString(), outputFile, appendOutput);
            } else {
                System.out.print(sb.toString());
            }
        }

        // 3. Reap jobs: Remove all "Done" jobs so they won't appear next time
        backgroundJobs.removeIf(job -> job.status.equals("Done"));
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

            PrintWriter writer =
                    new PrintWriter(new FileWriter(outputFile, append));

            writer.print(text);
            writer.close();

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static void writeError(String text, String errorFile, boolean append) {

        try {

            PrintWriter writer =
                    new PrintWriter(new FileWriter(errorFile, append));

            writer.print(text);
            writer.close();

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static String findExecutable(String command) {

        String pathEnv = System.getenv("PATH");

        if (pathEnv == null || pathEnv.isEmpty()) {
            return null;
        }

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

                if (c == '\'') {
                    inSingleQuotes = false;
                } else {
                    current.append(c);
                }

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

            // --- TOKENIZE THE PIPE SYMBOL ---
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

        if (current.length() > 0) {
            tokens.add(current.toString());
        }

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