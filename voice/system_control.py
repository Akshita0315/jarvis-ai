
import os
import re
import shutil
import subprocess
import webbrowser
from pathlib import Path
from urllib.parse import quote_plus


# ==================================================
# CONFIGURATION
# ==================================================

HOME = Path.home()

MANAGED_FOLDER = HOME / "Documents" / "JARVIS Files"

FOLDER_PATHS = {
    "downloads": HOME / "Downloads",
    "documents": HOME / "Documents",
    "desktop": HOME / "Desktop",
    "pictures": HOME / "Pictures",
    "music": HOME / "Music",
    "videos": HOME / "Videos",
    "jarvis files": MANAGED_FOLDER,
}

WEBSITES = {
    "google": "https://www.google.com",
    "youtube": "https://www.youtube.com",
    "github": "https://github.com",
    "gmail": "https://mail.google.com",
    "chatgpt": "https://chatgpt.com",
}

APPLICATIONS = {
    "notepad": ["notepad.exe"],
    "notes": ["notepad.exe"],
    "calculator": ["calc.exe"],
    "calc": ["calc.exe"],
    "paint": ["mspaint.exe"],
    "ms paint": ["mspaint.exe"],
    "file explorer": ["explorer.exe"],
    "explorer": ["explorer.exe"],
}

PENDING_ACTION = None


# ==================================================
# FILENAME NORMALIZATION
# ==================================================

def normalize_spoken_filename(query):
    query = query.strip().lower()

    replacements = {
        " dot txt": ".txt",
        " dot pdf": ".pdf",
        " dot docx": ".docx",
        " dot doc": ".doc",
        " dot jpg": ".jpg",
        " dot jpeg": ".jpeg",
        " dot png": ".png",
        " dot py": ".py",
        " dot csv": ".csv",
        " dot xlsx": ".xlsx",
        " underscore ": "_",
        " dash ": "-",
        " hyphen ": "-",
    }

    for spoken, symbol in replacements.items():
        query = query.replace(spoken, symbol)

    # Handle extensions spoken without the word "dot".
    extensions = [
        "txt", "pdf", "docx", "doc",
        "jpg", "jpeg", "png", "py", "csv", "xlsx"
    ]

    for extension in extensions:
        if query.endswith(" " + extension):
            query = query[:-(len(extension) + 1)] + "." + extension
            break

    return query.strip()


# ==================================================
# APPLICATION CONTROL
# ==================================================

def open_application(app_name):
    app_name = app_name.lower().strip()

    if app_name in APPLICATIONS:
        try:
            subprocess.Popen(APPLICATIONS[app_name])
            return f"Opening {app_name}."
        except Exception as error:
            return f"Unable to open {app_name}: {error}"

    if app_name in ["vs code", "visual studio code", "vscode"]:
        code_path = shutil.which("code")

        if code_path:
            subprocess.Popen([code_path])
            return "Opening Visual Studio Code."

        return "Visual Studio Code was not found."

    return None


# ==================================================
# WEBSITE CONTROL
# ==================================================

def open_website(site_name):
    site_name = site_name.lower().strip()

    if site_name in WEBSITES:
        webbrowser.open(WEBSITES[site_name])
        return f"Opening {site_name}."

    return None


def search_web(query):
    query = query.strip()

    if not query:
        return "Please tell me what you want to search."

    url = "https://www.google.com/search?q=" + quote_plus(query)
    webbrowser.open(url)

    return f"Searching Google for {query}."


# ==================================================
# FOLDER CONTROL
# ==================================================

def open_folder(folder_name):
    folder_name = folder_name.lower().strip()

    if folder_name not in FOLDER_PATHS:
        return None

    folder_path = FOLDER_PATHS[folder_name]

    try:
        folder_path.mkdir(parents=True, exist_ok=True)
        os.startfile(str(folder_path))
        return f"Opening {folder_name} folder."

    except Exception as error:
        return f"Unable to open folder: {error}"


# ==================================================
# FILE SEARCH
# ==================================================

def get_search_directories():
    directories = [
        HOME / "Desktop",
        HOME / "Documents",
        HOME / "Downloads",
    ]

    return [directory for directory in directories if directory.exists()]


def search_files(query):
    query = normalize_spoken_filename(query).lower().strip()

    if not query:
        return []

    results = []

    for directory in get_search_directories():
        try:
            for root, dirs, files in os.walk(directory):

                dirs[:] = [
                    folder for folder in dirs
                    if not folder.startswith(".")
                ]

                for filename in files:
                    if query in filename.lower():
                        results.append(Path(root) / filename)

                        if len(results) >= 30:
                            return results

        except (PermissionError, OSError):
            continue

    return results


def handle_file_search(query):
    results = search_files(query)

    if not results:
        return f"I couldn't find any files matching {query}."

    print("\nMatching files:")

    for index, path in enumerate(results, start=1):
        print(f"{index}. {path}")

    filenames = ", ".join(path.name for path in results[:10])

    return (
        f"I found {len(results)} matching files: {filenames}. "
        "Please specify the complete filename if needed."
    )


# ==================================================
# OPEN FILE
# ==================================================

def handle_open_file(query):
    query = normalize_spoken_filename(query).strip()

    if not query:
        return "Please tell me which file you want to open."

    results = search_files(query)

    if not results:
        return f"I couldn't find a file named {query}."

    exact_matches = [
        path for path in results
        if path.name.lower() == query.lower()
    ]

    if len(exact_matches) == 1:
        selected_file = exact_matches[0]

    elif len(exact_matches) > 1:
        results = exact_matches
        selected_file = None

    elif len(results) == 1:
        selected_file = results[0]

    else:
        selected_file = None

    if selected_file is None:
        print("\nMatching files:")

        for index, path in enumerate(results, start=1):
            print(f"{index}. {path}")

        filenames = ", ".join(path.name for path in results[:10])

        return (
            f"I found multiple matching files: {filenames}. "
            "Please specify the complete filename."
        )

    try:
        os.startfile(str(selected_file))
        return f"Opening {selected_file.name}."

    except Exception as error:
        return f"Unable to open the file: {error}"


# ==================================================
# MANAGED FILE OPERATIONS
# ==================================================

def ensure_managed_folder():
    MANAGED_FOLDER.mkdir(parents=True, exist_ok=True)


def get_managed_file(filename):
    filename = filename.strip()

    if not filename:
        return None

    # Only allow filenames, not directory paths.
    if (
        "/" in filename
        or "\\" in filename
        or filename in [".", ".."]
    ):
        return None

    ensure_managed_folder()

    return MANAGED_FOLDER / filename


# ==================================================
# CREATE FILE
# ==================================================

def request_create_file(filename):
    global PENDING_ACTION

    filename = normalize_spoken_filename(filename).strip()

    if not filename:
        return "Please provide a filename."

    if not Path(filename).suffix:
        filename += ".txt"

    file_path = get_managed_file(filename)

    if file_path is None:
        return "Invalid filename."

    if file_path.exists():
        return f"A file named {filename} already exists. I will not overwrite it."

    PENDING_ACTION = {
        "type": "create",
        "path": file_path,
    }

    return (
        f"I am ready to create {filename} in your JARVIS Files folder. "
        "Say confirm to proceed or cancel to stop."
    )


# ==================================================
# WRITE TO FILE
# ==================================================

def request_write_file(filename, content):
    global PENDING_ACTION

    filename = normalize_spoken_filename(filename).strip()

    file_path = get_managed_file(filename)

    if file_path is None:
        return "Invalid filename."

    if not file_path.exists() or not file_path.is_file():
        return f"I couldn't find {filename} in your JARVIS Files folder."

    PENDING_ACTION = {
        "type": "write",
        "path": file_path,
        "content": content,
    }

    return (
        f"I am ready to append content to {filename}. "
        "Say confirm to proceed or cancel to stop."
    )


# ==================================================
# DELETE FILE
# ==================================================

def request_delete_file(filename):
    global PENDING_ACTION

    filename = normalize_spoken_filename(filename).strip()

    if not filename:
        return "Which file would you like me to delete?"

    # Add .txt when no extension is provided.
    if not Path(filename).suffix:
        filename += ".txt"

    file_path = get_managed_file(filename)

    if file_path is None:
        return "Invalid filename."

    if not file_path.exists() or not file_path.is_file():
        return f"I couldn't find {filename} in your JARVIS Files folder."

    PENDING_ACTION = {
        "type": "delete",
        "path": file_path,
    }

    return (
        f"Are you sure you want to delete {filename}? "
        "Say confirm to proceed or cancel to stop."
    )


# ==================================================
# CONFIRM / CANCEL
# ==================================================

def confirm_pending_action():
    global PENDING_ACTION

    if PENDING_ACTION is None:
        return "There is no pending action to confirm."

    action = PENDING_ACTION
    PENDING_ACTION = None

    file_path = action["path"]

    try:
        if action["type"] == "create":

            if file_path.exists():
                return "The file already exists. No changes were made."

            file_path.touch()
            return f"File {file_path.name} created successfully."

        elif action["type"] == "write":

            if not file_path.exists():
                return "The file no longer exists."

            with open(file_path, "a", encoding="utf-8") as file:
                file.write(action["content"] + "\n")

            return f"Content added successfully to {file_path.name}."

        elif action["type"] == "delete":

            if not file_path.exists():
                return "The file no longer exists."

            file_path.unlink()
            return f"File {file_path.name} deleted successfully."

    except Exception as error:
        return f"Operation failed: {error}"

    return "Unknown action."


def cancel_pending_action():
    global PENDING_ACTION

    if PENDING_ACTION is None:
        return "There is no pending action to cancel."

    PENDING_ACTION = None

    return "The pending action has been cancelled."


# ==================================================
# LOCAL COMMAND HANDLER
# ==================================================

def handle_local_command(message):
    message = message.strip()
    command = message.lower().strip()

    if not command:
        return None

    # ----------------------------------------------
    # CONFIRMATION
    # ----------------------------------------------

    if command in [
        "confirm", "yes", "yes confirm",
        "proceed", "do it", "confirm it", "go ahead"
    ]:
        return confirm_pending_action()

    if command in [
        "cancel", "cancel it", "no",
        "no cancel", "don't do it", "do not do it"
    ]:
        if PENDING_ACTION is not None:
            return cancel_pending_action()

    # ----------------------------------------------
    # DELETE FILE
    # ----------------------------------------------

    if command == "delete file":
        return "Which file would you like me to delete?"

    if command.startswith("delete file "):
        filename = message[len("delete file "):].strip()
        return request_delete_file(filename)

    # ----------------------------------------------
    # CREATE FILE
    # ----------------------------------------------

    if command in ["create file", "create note file"]:
        return "What filename should I create?"

    if command.startswith("create note file "):
        filename = message[len("create note file "):].strip()
        return request_create_file(filename)

    if command.startswith("create file "):
        filename = message[len("create file "):].strip()
        return request_create_file(filename)

    # ----------------------------------------------
    # WRITE TO FILE
    # ----------------------------------------------

    for prefix in ["write to file ", "add to file "]:

        if command.startswith(prefix):
            details = message[len(prefix):].strip()

            if ":" not in details:
                return (
                    "Use this format: "
                    "write to file filename: your content."
                )

            filename, content = details.split(":", 1)

            return request_write_file(
                filename.strip(),
                content.strip()
            )

    # ----------------------------------------------
    # SEARCH FILES
    # ----------------------------------------------

    search_prefixes = [
        "find files ",
        "find file ",
        "search files for ",
        "search file for ",
        "search for file ",
    ]

    for prefix in search_prefixes:
        if command.startswith(prefix):
            query = message[len(prefix):].strip()
            return handle_file_search(query)

    # ----------------------------------------------
    # OPEN FILE / APPLICATION / WEBSITE / FOLDER
    # ----------------------------------------------

    if command.startswith("open file "):
        query = message[len("open file "):].strip()
        return handle_open_file(query)

    if command.startswith("open "):
        query = message[len("open "):].strip()

        app_response = open_application(query)
        if app_response:
            return app_response

        website_response = open_website(query)
        if website_response:
            return website_response

        folder_response = open_folder(query)
        if folder_response:
            return folder_response

        return handle_open_file(query)

    # ----------------------------------------------
    # OPEN WEBSITE
    # ----------------------------------------------

    if command.startswith("open website "):
        site_name = message[len("open website "):].strip()
        return open_website(site_name)

    # ----------------------------------------------
    # OPEN FOLDER
    # ----------------------------------------------

    if command.startswith("open folder "):
        folder_name = message[len("open folder "):].strip()
        return open_folder(folder_name)

    # ----------------------------------------------
    # WEB SEARCH
    # ----------------------------------------------

    for prefix in [
        "search web for ",
        "search google for ",
        "google ",
        "search ",
    ]:
        if command.startswith(prefix):
            query = message[len(prefix):].strip()
            return search_web(query)

    # ----------------------------------------------
    # UNKNOWN COMMAND
    # ----------------------------------------------

    return None
