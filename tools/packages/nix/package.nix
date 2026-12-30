# The published Linux package, made to run where libraries are not in /usr/lib.
{ lib, stdenv, fetchurl, autoPatchelfHook, makeWrapper, wrapGAppsHook3, alsa-lib, dbus, fontconfig, freetype, gtk3, libGL, webkitgtk_4_1, xorg, zlib }:
let
  release = builtins.fromJSON (builtins.readFile ./release.json);
in
stdenv.mkDerivation {
  pname = "rustify";
  inherit (release) version;
  src = fetchurl release.${stdenv.hostPlatform.system};

  nativeBuildInputs = [ autoPatchelfHook makeWrapper wrapGAppsHook3 ];
  buildInputs = [ alsa-lib dbus fontconfig freetype gtk3 libGL webkitgtk_4_1 stdenv.cc.cc.lib zlib ]
    ++ (with xorg; [ libX11 libXext libXi libXrender libXtst libXrandr libXcursor ]);
  # What Java's own libraries look for by themselves, one beside the other.
  appendRunpaths = [ "$ORIGIN" "$ORIGIN/server" ];
  # Stripped, the Java inside would no longer match its archive of classes.
  dontStrip = true;
  dontWrapGApps = true;

  installPhase = ''
    runHook preInstall
    mkdir -p $out/opt $out/bin
    cp -a . $out/opt/rustify
    mv $out/opt/rustify/portable $out/opt/rustify/store
    install -Dm644 lib/Rustify.png $out/share/icons/hicolor/256x256/apps/rustify.png
    install -Dm644 ${../templates/linux/rustify.desktop} $out/share/applications/rustify.desktop
    runHook postInstall
  '';
  postFixup = ''
    makeWrapper $out/opt/rustify/bin/Rustify $out/bin/rustify "''${gappsWrapperArgs[@]}" \
      --prefix LD_LIBRARY_PATH : ${lib.makeLibraryPath [ alsa-lib dbus fontconfig freetype gtk3 libGL xorg.libX11 xorg.libXcursor xorg.libXrandr ]}
  '';

  meta = {
    description = "Music player over your Spotify library, with the audio from a backend you choose";
    homepage = "https://github.com/PabloSoage/Rustify";
    license = lib.licenses.gpl3Only;
    sourceProvenance = [ lib.sourceTypes.binaryNativeCode lib.sourceTypes.binaryBytecode ];
    platforms = [ "x86_64-linux" "aarch64-linux" ];
    mainProgram = "rustify";
  };
}
