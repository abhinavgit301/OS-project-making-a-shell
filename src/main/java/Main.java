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
            Set.of("echo", "exit", "type", "pwd", "cd");

    public static void main(String[] args) {
        Scanner scanner = new Scanner(System.in);

        Path currentDirectory =
                Paths.get(System.getProperty("user.dir"))
                        .toAbsolutePath()
                        .normalize();

        while (true) {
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

            for (int i = 0; i < parts.size(); i++) {

                String token = parts.get(i);

                if ((token.equals(">") || token.equals("1>"))
                        && i + 1 < parts.size()) {

                    outputFile = parts.get(i + 1);

                    parts.remove(i + 1);
                    parts.remove(i);
                    i--;
                } else if (token.equals("2>")
                        && i + 1 < parts.size()) {

                    errorFile = parts.get(i + 1);

                    parts.remove(i + 1);
                    parts.remove(i);
                    i--;
                }
            }

            if (parts.isEmpty()) {
                continue;
            }

            // Ensure redirection files (and their directories) exist before executing the command.
            // This guarantees empty files are created when a command produces no errors/output.
            initializeFile(outputFile);
            initializeFile(errorFile);

            String command = parts.get(0);

            if (command.equals("exit")) {
                break;
            } else if (command.equals("echo")) {

                String result = "";

                if (parts.size() > 1) {
                    result = String.join(" ", parts.subList(1, parts.size()));
                }

                if (outputFile != null) {
                    writeOutput(result + System.lineSeparator(), outputFile);
                } else {
                    System.out.println(result);
                }
            } else if (command.equals("pwd")) {

                String result = currentDirectory.toString();

                if (outputFile != null) {
                    writeOutput(result + System.lineSeparator(), outputFile);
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
                        writeError(error + System.lineSeparator(), errorFile);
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
                        writeError(result + System.lineSeparator(), errorFile);
                    } else {
                        System.out.println(result);
                    }

                } else {

                    if (outputFile != null) {
                        writeOutput(result + System.lineSeparator(), outputFile);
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
                            pb.redirectOutput(new File(outputFile));
                        } else {
                            pb.redirectOutput(
                                    ProcessBuilder.Redirect.INHERIT);
                        }

                        if (errorFile != null) {
                            pb.redirectError(new File(errorFile));
                        } else {
                            pb.redirectError(
                                    ProcessBuilder.Redirect.INHERIT);
                        }

                        Process process = pb.start();
                        process.waitFor();

                    } catch (Exception e) {
                        e.printStackTrace();
                    }

                } else {

                    String error = command + ": command not found";

                    if (errorFile != null) {
                        writeError(error + System.lineSeparator(), errorFile);
                    } else {
                        System.out.println(error);
                    }
                }
            }
        }

        scanner.close();
    }

    // Helper method to create or truncate files required for redirection 
    private static void initializeFile(String filePath) {
        if (filePath == null) return;
        try {
            File file = new File(filePath);
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs(); // Creates missing parent directories for tests using nested paths
            }
            new FileWriter(file, false).close(); // Truncates or creates an empty file
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static void writeOutput(String text, String outputFile) {

        try {

            PrintWriter writer =
                    new PrintWriter(new FileWriter(outputFile, false));

            writer.print(text);
            writer.close();

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static void writeError(String text, String errorFile) {

        try {

            PrintWriter writer =
                    new PrintWriter(new FileWriter(errorFile, false));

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

                tokens.add(">");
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

            if ((currentToken.equals("1")
                    || currentToken.equals("2"))
                    && tokens.get(i + 1).equals(">")) {

                tokens.set(i, currentToken + ">");
                tokens.remove(i + 1);
                i--;
            }
        }

        return tokens;
    }
}