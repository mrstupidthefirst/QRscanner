import os
import secrets
import logging
from functools import wraps
from flask import Flask, flash, jsonify, redirect, render_template, request, session, url_for
from supabase import create_client, Client
from dotenv import load_dotenv

# Load environment variables
load_dotenv()

# Setup logging
logging.basicConfig(level=logging.INFO)
logger = logging.getLogger(__name__)

app = Flask(__name__)
app.secret_key = os.environ.get("FLASK_SECRET_KEY", "your-secret-key-change-this")

# Initialize Supabase client
supabase: Client = create_client(
    os.environ.get("SUPABASE_URL"),
    os.environ.get("SUPABASE_KEY")
)

def init_db():
    """Verify database tables exist. Tables should be created via Supabase dashboard."""
    try:
        # Check if users table exists by attempting to query it
        supabase.table("users").select("*").limit(1).execute()
        logger.info("Users table verified")
        
        # Check demandes table
        supabase.table("demandes").select("*").limit(1).execute()
        logger.info("Demandes table verified")
        
        # Check entities table
        supabase.table("entities").select("*").limit(1).execute()
        logger.info("Entities table verified")
    except Exception as e:
        logger.warning(f"Database tables may not exist. Please create them in Supabase dashboard: {e}")
        logger.info("Required tables: users, demandes, entities")

def login_required(role=None):
    def decorator(fn):
        @wraps(fn)
        def wrapper(*args, **kwargs):
            if "user_id" not in session:
                flash("Veuillez vous connecter.", "error")
                return redirect(url_for("home"))
            if role and session.get("role") != role:
                flash("Acces non autorise.", "error")
                return redirect(url_for("home"))
            return fn(*args, **kwargs)
        return wrapper
    return decorator

@app.route("/")
def home():
    return render_template("home.html")

@app.route("/login/<role>", methods=["POST"])
def login(role):
    username = request.form.get("username", "").strip()
    password = request.form.get("password", "").strip()
    
    try:
        # Query user from Supabase
        response = supabase.table("users").select("id,username,email,role,entite").eq("username", username).eq("password", password).execute()
        
        users = response.data
        if users and len(users) > 0:
            user = users[0]
            if user["role"] == role:
                session["user_id"] = user["id"]
                session["username"] = user["username"]
                session["role"] = user["role"]
                if role == "admin":
                    return redirect(url_for("admin_select_entity"))
                return redirect(url_for("user_dashboard"))
        
        flash("Identifiants invalides", "error")
        return redirect(url_for("home"))
    except Exception as e:
        logger.error(f"Login error: {e}")
        flash("Erreur de connexion", "error")
        return redirect(url_for("home"))

@app.route("/user/dashboard")
@login_required(role="user")
def user_dashboard():
    return render_template("user_home.html")

@app.route("/user/card/<int:demande_id>")
@login_required(role="user")
def user_card(demande_id):
    try:
        # Query demande from Supabase
        response = supabase.table("demandes").select("id,nom_prenom,entite_accueil,date_debut,date_fin,statut,qr_code_unique").eq("id", demande_id).eq("user_id", session["user_id"]).execute()
        
        demandes = response.data
        if not demandes or len(demandes) == 0 or demandes[0]["statut"] != "approuve":
            flash("Indisponible", "error")
            return redirect(url_for("user_dashboard"))
        
        demande = demandes[0]
        token = demande["qr_code_unique"]
        
        if not token:
            token = secrets.token_urlsafe(16)
            supabase.table("demandes").update({"qr_code_unique": token}).eq("id", demande_id).execute()
        
        qr_url = f"https://api.qrserver.com/v1/create-qr-code/?size=180x180&data={token}"
        return render_template("card.html", demande=demande, qr_url=qr_url)
    except Exception as e:
        logger.error(f"Error retrieving card: {e}")
        flash("Erreur lors de la récupération de la carte", "error")
        return redirect(url_for("user_dashboard"))

# --- MOBILE API ENDPOINT ---
@app.route("/verify_qr", methods=["POST"])
def verify_qr():
    data = request.get_json(force=True, silent=True)
    if not data or "cedcode" not in data:
        logger.error("400 Error: Missing 'cedcode' in JSON")
        return jsonify({"found": False, "error": "Field 'cedcode' required"}), 400
    
    token = data["cedcode"].strip()
    try:
        # Query demande from Supabase
        response = supabase.table("demandes").select("nom_prenom,statut").eq("qr_code_unique", token).execute()
        
        demandes = response.data
        if not demandes or len(demandes) == 0:
            return jsonify({"found": False, "message": "Code inconnu"}), 200
        
        demande = demandes[0]
        is_approved = (demande["statut"] == "approuve")
        return jsonify({
            "found": True,
            "nom_prenom": demande["nom_prenom"],
            "statut": demande["statut"],
            "approved": is_approved
        }), 200
    except Exception as e:
        logger.error(f"Internal Error: {e}")
        return jsonify({"error": str(e)}), 500

if __name__ == "__main__":
    init_db()
    app.run(host="0.0.0.0", port=5001, debug=True)
