import java.io.File;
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

            String command = parts.get(0);

            if (command.equals("exit")) {
                break;
            }

            else if (command.equals("echo")) {
                if (parts.size() > 1) {
                    System.out.println(
                            String.join(" ", parts.subList(1, parts.size()))
                    );
                } else {
                    System.out.println();
                }
            }

            else if (command.equals("pwd")) {
                System.out.println(currentDirectory);
            }

            else if (command.equals("cd")) {

                if (parts.size() < 2) {
                    continue;
                }

                String targetDir = parts.get(1);
                Path newPath;

                if (targetDir.equals("~")) {
                    newPath = Paths.get(System.getenv("HOME"));
                }
                else if (Paths.get(targetDir).isAbsolute()) {
                    newPath = Paths.get(targetDir).normalize();
                }
                else {
                    newPath = currentDirectory.resolve(targetDir).normalize();
                }

                if (Files.exists(newPath) && Files.isDirectory(newPath)) {
                    currentDirectory = newPath;
                } else {
                    System.out.println(
                            "cd: " + targetDir + ": No such file or directory");
                }
            }

            else if (command.equals("type")) {

                if (parts.size() < 2) {
                    continue;
                }

                String target = parts.get(1);

                if (BUILTINS.contains(target)) {
                    System.out.println(target + " is a shell builtin");
                } else {
                    String executablePath = findExecutable(target);

                    if (executablePath != null) {
                        System.out.println(target + " is " + executablePath);
                    } else {
                        System.out.println(target + ": not found");
                    }
                }
            }

            else {

                if (findExecutable(command) != null) {
                    try {
                        ProcessBuilder pb = new ProcessBuilder(parts);

                        pb.directory(currentDirectory.toFile());
                        pb.inheritIO();

                        Process process = pb.start();
                        process.waitFor();

                    } catch (Exception e) {
                        e.printStackTrace();
                    }
                } else {
                    System.out.println(command + ": command not found");
                }
            }
        }

        scanner.close();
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

            // Inside single quotes: everything literal
            if (inSingleQuotes) {

                if (c == '\'') {
                    inSingleQuotes = false;
                } else {
                    current.append(c);
                }

                continue;
            }

            // Inside double quotes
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

            // Backslash escaping outside quotes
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

        return tokens;
    }
}