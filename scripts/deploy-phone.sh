#!/usr/bin/env bash
set -e

GREEN='\033[0;32m'
RED='\033[0;31m'
YELLOW='\033[1;33m'
NC='\033[0m' # No Color

ENV_FILE=".deploy_env"

# 1. Read local .deploy_env configuration if it exists
if [ -f "$ENV_FILE" ]; then
    echo -e "${GREEN}==> Loading configuration from $ENV_FILE...${NC}"
    set -a
    source "$ENV_FILE"
    set +a
else
    echo -e "${YELLOW}Warning: $ENV_FILE not found. Using default behavior.${NC}"
fi

# 2. Check device connectivity and existence
echo -e "${GREEN}==> Verifying device connection...${NC}"

# Get list of connected/authorized devices
CONNECTED_DEVICES=$(adb devices | grep -w "device" | awk '{print $1}')

if [ -z "$CONNECTED_DEVICES" ]; then
    echo -e "${RED}Error: No Android devices or emulators are currently connected via ADB.${NC}"
    exit 1
fi

# Determine target device logic
if [ -n "$DEVICE_NAME" ]; then
    # Check if the specific DEVICE_NAME exists in the connected list
    if echo "$CONNECTED_DEVICES" | grep -qx "$DEVICE_NAME"; then
        TARGET_FLAG="-s $DEVICE_NAME"
        echo -e "${GREEN}Found target device: $DEVICE_NAME${NC}"
    else
        echo -e "${RED}Error: Configured device '$DEVICE_NAME' was not found or is unauthorized.${NC}"
        echo -e "Currently connected devices:"
        adb devices
        exit 1
    fi
else
    # Auto-select if only one device is connected, or pick the first one
    TARGET_DEVICE=$(echo "$CONNECTED_DEVICES" | head -n 1)
    TARGET_FLAG="-s $TARGET_DEVICE"
    echo -e "${YELLOW}No DEVICE_NAME specified in .deploy_env. Auto-selected device: $TARGET_DEVICE${NC}"
fi

# 3. Build debug APK with Gradle
echo -e "${GREEN}==> Building debug APK with Gradle...${NC}"
./gradlew assembleDebug

APK_PATH=${PACKAGE_TO_DEPLOY}

if [ ! -f "$APK_PATH" ]; then
    echo -e "${RED}Error: APK build failed or output not found at $APK_PATH${NC}"
    exit 1
fi

# 4. Push and Install APK to the verified device
echo -e "${GREEN}==> Installing APK to device...${NC}"
adb $TARGET_FLAG install -r "$APK_PATH"

# 5. Optional: Auto-launch app if PACKAGE_NAME is configured
if [ -n "$PACKAGE_NAME" ]; then
    ACTIVITY_PATH="${PACKAGE_NAME}/${MAIN_ACTIVITY}"
    echo -e "${GREEN}==> Launching $ACTIVITY_PATH...${NC}"
    adb $TARGET_FLAG shell am start -n "$ACTIVITY_PATH" || true
fi

echo -e "${GREEN}==> Success! App deployed successfully.${NC}"
