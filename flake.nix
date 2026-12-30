{
  description = "Rustify, a music player: nix run github:PabloSoage/Rustify";
  inputs.nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";
  outputs = { self, nixpkgs }:
    let
      each = f: nixpkgs.lib.genAttrs [ "x86_64-linux" "aarch64-linux" ] (system: f nixpkgs.legacyPackages.${system});
    in
    {
      packages = each (pkgs: rec {
        rustify = pkgs.callPackage ./tools/packages/nix/package.nix { };
        default = rustify;
      });
    };
}
