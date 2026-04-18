Install plugins by unzipping them into this folder.

Leave the package.json file in this folder in place. It defines how plugin entry files are loaded.

After installing a plugin, this folder should contain one directory per plugin:

  <plugin-id>/
    plugin.json
    generated/
      main.js

Some plugins may also include additional files such as:

  <plugin-id>/
    native/
    runtime/

The app discovers plugins from the directories directly inside this folder.

Quit and reopen the app after installing, removing, or updating a plugin.
