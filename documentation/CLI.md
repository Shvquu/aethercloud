# Command line

`aether` controls the cloud from a terminal or a script. It is a client of the [REST API](API.md), so it works on any machine that reaches
the controller, and it can do only what the signed-in account may do.

## Install

The controller installer sets it up on the controller's machine. For another machine, take `aether-cli-<version>` from the releases page,
unpack it and put its `bin` directory on the `PATH`. It needs Java 21 or newer. Windows uses `aether.bat` from the zip archive.

On the controller's machine, `sudo aether update` [upgrades](INSTALLATION.md#upgrades) the whole installation, including the command line, and `sudo aether tunnel start`
makes the dashboard [reachable from everywhere](INSTALLATION.md#cloudflare-tunnel). A command line of its own is replaced by unpacking the new archive.

## Sign in

```sh
aether login --url https://cloud.example.com
```

It asks for account and password and keeps the session in `~/.config/aether/cli.json`, which only you can read. A certificate that is not
from a public authority is trusted with `--ca-certificate FILE`.

Scripts use an [API token](API.md#sign-in) instead, which needs no file:

```sh
export AETHER_URL=https://cloud.example.com
export AETHER_TOKEN=aet_…
aether server list --json
```

| Environment variable | |
| --- | --- |
| `AETHER_URL` | Controller address; several are separated by commas, and the one that leads is used |
| `AETHER_TOKEN` | API token; wins over a stored session |
| `XDG_CONFIG_HOME` | Directory for `aether/cli.json` instead of `~/.config` |

## Examples

```sh
aether settings --accept-eula                          # once: you accept the Minecraft EULA
aether root register eu-1 --region eu                  # prints the command that joins the machine
aether group create Lobby --minecraft 1.21.11 --min 2 --max 10 --memory 2048 --scaling --initial
aether proxy group create Proxy --min 1 --memory 512
aether server list --group Lobby
aether server logs Lobby-1 --follow
aether server command Lobby-1 say Hello
aether group export Lobby > lobby.yml                  # change it, then:
aether group apply lobby.yml
aether template create lobby --from ./lobby            # files for every server of a group
aether template upload lobby ./lobby --note "New spawn" --deploy
aether root drain eu-1                                 # empty a machine before maintenance
aether monitor                                         # live overview
```

`aether help server create` explains a single command. `source <(aether completion)` adds completion for bash and zsh.

## In scripts

- `--json` prints the objects of the API, `--quiet` only names. Messages go to standard error, results to standard output.
- `--yes` answers questions before something is deleted or replaced. Without a terminal and without `--yes`, such a command ends with an error.
- Commands that start, stop or deploy wait until that is done, and fail if it fails. `--no-wait` returns at once.

| Exit code | |
| --- | --- |
| 0 | Done |
| 1 | The controller refused it, or it failed |
| 2 | The command was wrong |
| 3 | Not signed in, or not allowed |
| 4 | No controller can be reached |

## Every command

These options work with each command:

| Option | |
| --- | --- |
| `--url URL` | Controller address; several are separated by commas |
| `--json` | Print results as JSON |
| `-q`, `--quiet` | Print only results; lists print only names |
| `-v`, `--verbose` | Print details about requests and errors |
| `-y`, `--yes` | Do not ask for confirmation |
| `--no-color` | Print without colors |
| `--config FILE` | Settings file of this client |
| `-h`, `--help` | Show help |

<!-- begin generated reference -->
### General

| Command | |
| --- | --- |
| `aether completion` | Print the completion script for bash and zsh, for example: source <(aether completion) |
| `aether config [KEY] [VALUE]` | Show or change the settings of this client<br>`KEY` url or ca-certificate<br>`VALUE` New value; an empty one removes the setting |
| `aether diagnostics` | Examine the installation for problems |
| `aether help [COMMAND…]` | Show help for a command, for example: aether help server logs |
| `aether login` | Sign in and remember the session. Reads the password from standard input in scripts.<br>`-u`, `--username USERNAME` Account name<br>`--token` Store an API token, read from standard input, instead of signing in<br>`--ca-certificate FILE` PEM file with the certificate of the controller |
| `aether logout` | End the session and forget the token |
| `aether metrics` | Print current metrics, or their history<br>`--range RANGE` History such as 1h or 7d<br>`--prometheus` Print the Prometheus text format |
| `aether monitor` | Follow the state of the cloud<br>`--interval INTERVAL` Seconds between updates (default: 2)<br>`--once` Print once and end |
| `aether settings` | Show or change the settings of the cloud<br>`--name NAME` Name of the network<br>`--accept-eula` Accept the Minecraft EULA (https://aka.ms/MinecraftEULA), which servers need to start<br>`--stats-interval SECONDS` Time between usage reports |
| `aether status` | Show the state of the cloud |
| `aether update` | Download the newest release and upgrade this machine to it. Needs root, for example with sudo<br>`--check` Only show whether there is a newer release<br>`--to VERSION` Install this release instead of the newest one<br>`--no-backup` Do not save a backup of the controller first |
| `aether version` | Show the versions of client and controller |

### aether backup

Manage backups of persistent servers and proxies.

| Command | |
| --- | --- |
| `aether backup create NAME…` | Back up servers or proxies; they keep running<br>`--note NOTE` Why, for the list<br>`--no-wait` Return without waiting until the backups are finished |
| `aether backup delete ID…` | Delete backups |
| `aether backup info ID` | Show everything about one backup |
| `aether backup list` | List backups, newest first<br>`--server NAME` Only backups of this server or proxy |
| `aether backup restore ID` | Replace the files of a stopped server with those of a backup<br>`--to NAME` Another persistent server, for example when the original was deleted<br>`--discard-current` Do not back up the current files first<br>`--no-wait` Return without waiting until the files are in place |

### aether group

Manage server groups.

| Command | |
| --- | --- |
| `aether group apply FILE` | Create or replace a group from a YAML or JSON file ('-' reads standard input)<br>`--set-files-aside` Allow a group to stop being persistent: at their next start, its servers begin with fresh files, and the previous ones are moved to 'discarded' on their root |
| `aether group create NAME` | Create a group from options, or from a file with 'apply'<br>`--type TYPE` Software: PAPER, PURPUR, VELOCITY, CUSTOM<br>`--minecraft VERSION` Minecraft version, or the Velocity version of a proxy group<br>`--min MIN` Servers that always run (default: 1)<br>`--max MAX` Upper limit for scaling<br>`--memory MEMORY` Heap of one server in MiB<br>`--template TEMPLATE` Template; repeat it for several, later ones win<br>`--max-players PLAYERS` Players per server<br>`--scaling` Start and stop servers by demand<br>`--persistent` Servers keep their files and stay on their root<br>`--initial` New players join this group<br>`--root-group GROUP` Only use roots of this group<br>`--region REGION` Only use roots in this region |
| `aether group delete NAME` | Delete a group<br>`--force` Also delete its servers and their files |
| `aether group export NAME` | Print the definition as YAML, for 'apply' |
| `aether group info NAME` | Show one group |
| `aether group list` | List groups |
| `aether group maintenance NAME [on\|off]` | Close a group for players, or open it again |
| `aether group scale NAME COUNT\|auto` | Set the number of servers, or return to automatic |

### aether module

Manage controller modules.

| Command | |
| --- | --- |
| `aether module call ID METHOD PATH [FILE]` | Call an endpoint of a module, for example: aether module call cloudflare GET /records<br>`FILE` YAML or JSON body, '-' for standard input |
| `aether module configure ID FILE` | Change the settings of a module from a YAML or JSON file ('-' reads standard input) |
| `aether module disable ID` | Disable a module |
| `aether module enable ID` | Enable a module |
| `aether module list` | List installed modules |

### aether node

Manage node agents.

| Command | |
| --- | --- |
| `aether node info NAME` | Show one node agent |
| `aether node list` | List node agents |
| `aether node logs NAME` | Show the log of the agent<br>`-n`, `--lines LINES` How many lines (default: 100) |
| `aether node register NAME` | Register a machine and print the command that joins it; 'root register' has more options<br>`--region REGION` Region such as eu |
| `aether node restart NAME` | Restart the agent; servers keep running |
| `aether node status NAME` | Check a node agent; the exit code is 0 only if it is online |

### aether player

See and move players.

| Command | |
| --- | --- |
| `aether player kick PLAYER [REASON…]` | Disconnect a player |
| `aether player list` | List online players |
| `aether player send PLAYER SERVER` | Send a player to a server |

### aether proxy

Manage proxies and proxy groups.

| Command | |
| --- | --- |
| `aether proxy command NAME COMMAND…` | Send a command to the console |
| `aether proxy create GROUP` | Create one or more in a group and start them<br>`-n`, `--count COUNT` How many (default: 1)<br>`--root ROOT` Root server to use instead of the best one<br>`--no-start` Only create<br>`--no-wait` Return without waiting until they run |
| `aether proxy delete NAME…` | Delete, including all files; backups stay |
| `aether proxy info NAME` | Show everything about one |
| `aether proxy list` | List with state, version, players and usage<br>`--group GROUP` Only this group<br>`--root ROOT` Only this root server<br>`--state STATE` Only this state: PENDING, PREPARING, STARTING, RUNNING, STOPPING, STOPPED, CRASHED, LOST |
| `aether proxy logs NAME` | Show the console<br>`-n`, `--lines LINES` How many lines (default: 100)<br>`-f`, `--follow` Keep printing new lines |
| `aether proxy metrics NAME` | Show usage over time<br>`--range RANGE` Such as 30m, 6h or 7d (default: 1h) |
| `aether proxy restart NAME…` | Restart<br>`--no-wait` Return without waiting until they run again |
| `aether proxy start NAME…` | Start<br>`--no-wait` Return without waiting until they run |
| `aether proxy stop NAME…` | Stop<br>`--force` End the process at once, without saving<br>`--no-wait` Return without waiting until they have stopped |

### aether proxy group

Manage proxy groups.

| Command | |
| --- | --- |
| `aether proxy group apply FILE` | Create or replace a group from a YAML or JSON file ('-' reads standard input)<br>`--set-files-aside` Allow a group to stop being persistent: at their next start, its servers begin with fresh files, and the previous ones are moved to 'discarded' on their root |
| `aether proxy group create NAME` | Create a group from options, or from a file with 'apply'<br>`--type TYPE` Software: PAPER, PURPUR, VELOCITY, CUSTOM<br>`--minecraft VERSION` Minecraft version, or the Velocity version of a proxy group<br>`--min MIN` Servers that always run (default: 1)<br>`--max MAX` Upper limit for scaling<br>`--memory MEMORY` Heap of one server in MiB<br>`--template TEMPLATE` Template; repeat it for several, later ones win<br>`--max-players PLAYERS` Players per server<br>`--scaling` Start and stop servers by demand<br>`--persistent` Servers keep their files and stay on their root<br>`--initial` New players join this group<br>`--root-group GROUP` Only use roots of this group<br>`--region REGION` Only use roots in this region |
| `aether proxy group delete NAME` | Delete a group<br>`--force` Also delete its servers and their files |
| `aether proxy group endpoints NAME` | Show which proxies should get new players, best first<br>`--strategy STRATEGY` Instead of the one of the group<br>`--from-region REGION` Where the players are |
| `aether proxy group export NAME` | Print the definition as YAML, for 'apply' |
| `aether proxy group info NAME` | Show one group |
| `aether proxy group list` | List groups |
| `aether proxy group maintenance NAME [on\|off]` | Close a group for players, or open it again |
| `aether proxy group scale NAME COUNT\|auto` | Set the number of servers, or return to automatic |

### aether root

Manage root servers.

| Command | |
| --- | --- |
| `aether root delete NAME` | Remove a root from the cloud<br>`--force` Also forget servers that are still on it |
| `aether root disable NAME` | Take a root out of use |
| `aether root drain NAME [on\|off]` | Move servers to other roots |
| `aether root enable NAME` | Use a root again |
| `aether root enroll NAME` | Print a new join command, for a reinstalled machine |
| `aether root info NAME` | Show one root server |
| `aether root list` | List root servers |
| `aether root maintenance NAME [on\|off]` | Place nothing new on a root; what runs keeps running |
| `aether root metrics NAME` | Show usage over time<br>`--range RANGE` Such as 30m, 6h or 7d (default: 1h) |
| `aether root register NAME` | Register a root server and print the command that joins it<br>`--public-address ADDRESS` Address players use for proxies on it<br>`--private-address ADDRESS` Address other roots use to reach its servers<br>`--network NETWORK` Roots with the same value reach each other by private address<br>`--region REGION` Region such as eu<br>`--tag TAG` Tag; repeat it for several<br>`--group GROUP` Root group; repeat it for several<br>`--priority PRIORITY` Higher values are preferred<br>`--ports START-END` Ports for servers (default: 30000-30999) |

### aether server

Manage servers.

| Command | |
| --- | --- |
| `aether server command NAME COMMAND…` | Send a command to the console |
| `aether server create GROUP` | Create one or more in a group and start them<br>`-n`, `--count COUNT` How many (default: 1)<br>`--root ROOT` Root server to use instead of the best one<br>`--no-start` Only create<br>`--no-wait` Return without waiting until they run |
| `aether server delete NAME…` | Delete, including all files; backups stay |
| `aether server info NAME` | Show everything about one |
| `aether server list` | List with state, version, players and usage<br>`--group GROUP` Only this group<br>`--root ROOT` Only this root server<br>`--state STATE` Only this state: PENDING, PREPARING, STARTING, RUNNING, STOPPING, STOPPED, CRASHED, LOST |
| `aether server logs NAME` | Show the console<br>`-n`, `--lines LINES` How many lines (default: 100)<br>`-f`, `--follow` Keep printing new lines |
| `aether server metrics NAME` | Show usage over time<br>`--range RANGE` Such as 30m, 6h or 7d (default: 1h) |
| `aether server restart NAME…` | Restart<br>`--no-wait` Return without waiting until they run again |
| `aether server start NAME…` | Start<br>`--no-wait` Return without waiting until they run |
| `aether server stop NAME…` | Stop<br>`--force` End the process at once, without saving<br>`--no-wait` Return without waiting until they have stopped |

### aether template

Manage templates.

| Command | |
| --- | --- |
| `aether template activate NAME VERSION` | Use a version for servers that start from now on |
| `aether template create NAME` | Create a template, optionally with its first version<br>`--scope SCOPE` GLOBAL, GROUP, SERVER (default: GROUP)<br>`--storage STORAGE` CENTRAL, NODE_LOCAL, HTTP (default: CENTRAL)<br>`--parent PARENT` Template to build on<br>`--description DESCRIPTION`<br>`--variable NAME=VALUE` Value that replaces the placeholder of this name in files; repeat it for several<br>`--from PATH` Directory or zip archive with the files |
| `aether template delete NAME` | Delete a template with all versions |
| `aether template deploy NAME` | Bring a version to running servers, one after the other<br>`--version-number N` Version to use (default: the active one)<br>`--no-rollback` Do not return to the previous version when a server fails to start<br>`--no-wait` Return without waiting for the end |
| `aether template download NAME VERSION FILE` | Download a version as a zip archive |
| `aether template info NAME` | Show a template and its versions |
| `aether template list` | List templates |
| `aether template upload NAME PATH` | Upload a directory or zip archive as a new version<br>`--note NOTE` What has changed<br>`--deploy` Also bring it to running servers |

### aether token

Manage API tokens.

| Command | |
| --- | --- |
| `aether token create NAME` | Create an API token and print it once<br>`--scope SCOPE` Permission such as instances.read or *; repeat it for several<br>`--allow-ip ADDRESS` Address or CIDR range that may use it<br>`--expires-in-days DAYS` |
| `aether token list` | List API tokens |
| `aether token revoke ID` | Revoke an API token at once |

### aether tunnel

Make the dashboard reachable through Cloudflare, without an open port.

| Command | |
| --- | --- |
| `aether tunnel start` | Start the tunnel. Without options it gets a random address, which changes with every start. Needs root, for example with sudo<br>`--hostname NAME` Use this name of a domain that you have at Cloudflare. Prints a link to sign in with<br>`--token` Use a tunnel that you created in Cloudflare's dashboard. Asks for its token, or reads it from standard input |
| `aether tunnel status` | Show whether the tunnel is connected, and the address of the dashboard |
| `aether tunnel stop` | Stop the tunnel. Needs root, for example with sudo |

<!-- end generated reference -->
