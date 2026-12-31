# shellcheck shell=bash
# Runs inside of a screen session: shows the console of a server and passes on what is typed. Ending this does not touch the server.
# Arguments: console file, named pipe the server reads, process id of the server
console=$1 input=$2 server=$3
[ -p "$input" ] || exit 1
exec 3<> "$input"

# Ctrl-C, Ctrl-Z and Ctrl-S have no meaning here.
stty intr undef quit undef susp undef -ixon
# Bash says that line editing is off, but takes the settings.
bind 'set disable-completion on' 2> /dev/null
bind 'set enable-bracketed-paste off' 2> /dev/null

{
    tail -n 1000 --pid="$server" -f -- "$console" 2> /dev/null
    kill "$$"
} &

while true; do
    if IFS= read -er line; then
        line=${line//[[:cntrl:]]/}
        if [ -n "$line" ]; then
            history -s -- "$line"
            printf '%s\n' "$line" >&3
        fi
    else
        sleep 0.2 # Ctrl-D
    fi
done
